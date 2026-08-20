package com.haozgpt.module.agent.workflow;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.NullNode;

public final class WorkflowExecutor {

    private static final int MAX_NODE_OUTPUT_BYTES = 256 * 1024;
    private static final long DISCONNECT_POLL_MILLIS = 100L;

    private final ExecutorService executorService;
    private final Duration runTimeout;
    private final Duration nodeTimeout;

    /**
     * 创建只支持无环工作流的执行器。
     *
     * @param executorService 节点任务执行器
     * @param runTimeout 单次运行期限
     * @param nodeTimeout 单节点默认期限
     */
    public WorkflowExecutor(
            ExecutorService executorService,
            Duration runTimeout,
            Duration nodeTimeout) {
        this.executorService = executorService;
        this.runTimeout = runTimeout;
        this.nodeTimeout = nodeTimeout;
    }

    /**
     * 按拓扑顺序执行工作流，并只激活条件节点命中的分支。
     *
     * @param workflow 已校验工作流
     * @param nodeRunner 节点调用器
     * @param eventConsumer 运行事件接收器
     * @param disconnected 客户端断开状态
     * @return 工作流执行结果
     */
    public WorkflowResult execute(
            JsonNode workflow,
            NodeRunner nodeRunner,
            Consumer<WorkflowEvent> eventConsumer,
            BooleanSupplier disconnected) {
        Graph graph = readGraph(workflow);
        Map<String, JsonNode> outputs = new LinkedHashMap<>();
        Set<String> activeEdgeIds = new HashSet<>();
        JsonNode finalOutput = NullNode.getInstance();
        Instant runDeadline = Instant.now().plus(runTimeout);

        for (Node node : graph.topologicalNodes()) {
            if (!isActive(node, graph.incoming().get(node.id()), activeEdgeIds)) {
                continue;
            }
            ensureConnected(disconnected, node.id());
            Instant startedAt = Instant.now();
            NodeContext context = new NodeContext(
                    node.id(),
                    node.type(),
                    node.config().deepCopy(),
                    Map.copyOf(outputs));
            eventConsumer.accept(WorkflowEvent.started(node, startedAt, context));
            try {
                AtomicInteger streamedBytes = new AtomicInteger();
                NodeResult result = runNode(
                        context,
                        nodeRunner,
                        delta -> {
                            int total = streamedBytes.addAndGet(
                                    delta.getBytes(StandardCharsets.UTF_8).length);
                            if (total > MAX_NODE_OUTPUT_BYTES) {
                                throw failed(
                                        node.id(),
                                        "workflow-node-output-too-large",
                                        "节点输出超过 256 KiB 限制");
                            }
                            eventConsumer.accept(WorkflowEvent.textDelta(node, delta));
                        },
                        disconnected,
                        runDeadline);
                JsonNode output = result.output() == null
                        ? NullNode.getInstance()
                        : result.output().deepCopy();
                enforceOutputLimit(node.id(), output);
                long durationMs = Duration.between(startedAt, Instant.now()).toMillis();
                outputs.put(node.id(), output);
                finalOutput = output;
                eventConsumer.accept(WorkflowEvent.output(node, output, durationMs));
                result.citations().forEach(citation ->
                        eventConsumer.accept(WorkflowEvent.citation(node, citation)));
                activateOutgoingEdges(
                        graph.outgoing().get(node.id()),
                        result.selectedPort(),
                        activeEdgeIds);
            } catch (WorkflowExecutionException exception) {
                eventConsumer.accept(WorkflowEvent.failed(
                        node,
                        exception.errorType(),
                        exception.getMessage(),
                        Duration.between(startedAt, Instant.now()).toMillis()));
                throw exception;
            }
        }
        return new WorkflowResult(finalOutput, Map.copyOf(outputs));
    }

    /**
     * 在节点期限内执行任务，并周期性检查客户端断开和运行总期限。
     *
     * @param context 节点上下文
     * @param nodeRunner 节点调用器
     * @param textDeltaConsumer 文本增量接收器
     * @param disconnected 客户端断开状态
     * @param runDeadline 运行截止时间
     * @return 节点结果
     */
    private NodeResult runNode(
            NodeContext context,
            NodeRunner nodeRunner,
            Consumer<String> textDeltaConsumer,
            BooleanSupplier disconnected,
            Instant runDeadline) {
        Future<NodeResult> future = executorService.submit(
                () -> nodeRunner.run(context, textDeltaConsumer));
        Instant nodeDeadline = Instant.now().plus(nodeTimeout);
        try {
            while (true) {
                if (disconnected.getAsBoolean()) {
                    future.cancel(true);
                    throw failed(
                            context.nodeId(),
                            "client-disconnected",
                            "客户端已断开连接");
                }
                Instant deadline = nodeDeadline.isBefore(runDeadline) ? nodeDeadline : runDeadline;
                long remainingMs = Duration.between(Instant.now(), deadline).toMillis();
                if (remainingMs <= 0) {
                    future.cancel(true);
                    throw failed(
                            context.nodeId(),
                            "workflow-node-timeout",
                            "节点执行超时");
                }
                try {
                    return future.get(
                            Math.min(remainingMs, DISCONNECT_POLL_MILLIS),
                            TimeUnit.MILLISECONDS);
                } catch (TimeoutException ignored) {
                    // 短轮询用于及时发现 SSE 客户端断开。
                }
            }
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw failed(
                    context.nodeId(),
                    "workflow-node-interrupted",
                    "节点执行被中断");
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof WorkflowExecutionException workflowException) {
                throw workflowException;
            }
            if (disconnected.getAsBoolean()) {
                throw failed(
                        context.nodeId(),
                        "client-disconnected",
                        "客户端已断开连接");
            }
            throw failed(
                    context.nodeId(),
                    "workflow-node-failed",
                    safeNodeError(cause));
        }
    }

    /**
     * 读取节点与连接，并生成稳定拓扑顺序。
     *
     * @param workflow 工作流 JSON
     * @return 可执行图
     */
    private Graph readGraph(JsonNode workflow) {
        Map<String, Node> nodes = new LinkedHashMap<>();
        for (JsonNode node : workflow.path("nodes")) {
            String id = node.path("id").asString();
            String type = normalizedNodeType(node);
            JsonNode config = node.has("config")
                    ? node.path("config")
                    : node.path("data").path("config");
            nodes.put(id, new Node(id, type, config));
        }
        Map<String, List<Edge>> incoming = new HashMap<>();
        Map<String, List<Edge>> outgoing = new HashMap<>();
        Map<String, Integer> indegree = new HashMap<>();
        nodes.keySet().forEach(nodeId -> {
            incoming.put(nodeId, new ArrayList<>());
            outgoing.put(nodeId, new ArrayList<>());
            indegree.put(nodeId, 0);
        });
        for (JsonNode edge : workflow.path("edges")) {
            Edge definition = new Edge(
                    edge.path("id").asString(),
                    firstText(edge, "sourceNodeId", "source"),
                    firstText(edge, "targetNodeId", "target"),
                    textOrDefault(edge.path("sourcePort"), "output"));
            outgoing.get(definition.sourceId()).add(definition);
            incoming.get(definition.targetId()).add(definition);
            indegree.compute(definition.targetId(), (nodeId, value) -> value + 1);
        }
        ArrayDeque<String> ready = new ArrayDeque<>();
        nodes.keySet().stream()
                .filter(nodeId -> indegree.get(nodeId) == 0)
                .forEach(ready::addLast);
        List<Node> ordered = new ArrayList<>(nodes.size());
        while (!ready.isEmpty()) {
            String nodeId = ready.removeFirst();
            ordered.add(nodes.get(nodeId));
            for (Edge edge : outgoing.get(nodeId)) {
                int remaining =
                        indegree.compute(edge.targetId(), (id, value) -> value - 1);
                if (remaining == 0) {
                    ready.addLast(edge.targetId());
                }
            }
        }
        if (ordered.size() != nodes.size()) {
            throw failed(null, "workflow-invalid", "工作流不能包含循环");
        }
        return new Graph(
                List.copyOf(ordered),
                immutableEdgeMap(incoming),
                immutableEdgeMap(outgoing));
    }

    /**
     * 判断节点是否由开始节点或已激活连接触发。
     *
     * @param node 当前节点
     * @param incomingEdges 入边
     * @param activeEdgeIds 已激活连接
     * @return 是否执行
     */
    private boolean isActive(
            Node node,
            List<Edge> incomingEdges,
            Set<String> activeEdgeIds) {
        return "START".equals(node.type())
                || incomingEdges.stream().anyMatch(edge -> activeEdgeIds.contains(edge.id()));
    }

    /**
     * 根据条件节点选中端口激活后继连接。
     *
     * @param outgoingEdges 出边
     * @param selectedPort 条件选中端口，普通节点为空
     * @param activeEdgeIds 已激活连接
     */
    private void activateOutgoingEdges(
            List<Edge> outgoingEdges,
            String selectedPort,
            Set<String> activeEdgeIds) {
        outgoingEdges.stream()
                .filter(edge -> selectedPort == null || selectedPort.equals(edge.sourcePort()))
                .map(Edge::id)
                .forEach(activeEdgeIds::add);
    }

    /**
     * 拒绝超过工作流节点硬上限的输出。
     *
     * @param nodeId 节点标识
     * @param output 节点输出
     */
    private void enforceOutputLimit(String nodeId, JsonNode output) {
        if (output.toString().getBytes(StandardCharsets.UTF_8).length > MAX_NODE_OUTPUT_BYTES) {
            throw failed(
                    nodeId,
                    "workflow-node-output-too-large",
                    "节点输出超过 256 KiB 限制");
        }
    }

    /**
     * 检查调用方是否已经断开连接。
     *
     * @param disconnected 断开状态
     * @param nodeId 当前节点标识
     */
    private void ensureConnected(BooleanSupplier disconnected, String nodeId) {
        if (disconnected.getAsBoolean()) {
            throw failed(nodeId, "client-disconnected", "客户端已断开连接");
        }
    }

    /**
     * 将节点异常转换为不包含外部敏感详情的固定说明。
     *
     * @param cause 原始异常
     * @return 安全错误说明
     */
    private String safeNodeError(Throwable cause) {
        if (cause instanceof com.haozgpt.web.error.HaozGptProblemException problem) {
            return problem.title();
        }
        if (cause instanceof com.haozgpt.ai.core.exception.ModelClientException) {
            return "模型调用失败";
        }
        if (cause instanceof IllegalArgumentException) {
            return "节点输入或配置无效";
        }
        return "节点执行失败";
    }

    /**
     * 规范化节点类型，兼容 Vue Flow 数据结构。
     *
     * @param node 节点 JSON
     * @return 标准节点类型
     */
    private String normalizedNodeType(JsonNode node) {
        String type = node.path("type").asString("");
        if ("workflow".equalsIgnoreCase(type)) {
            type = node.path("data").path("kind").asString("");
        }
        return switch (type.toLowerCase()) {
            case "start" -> "START";
            case "llm" -> "LLM";
            case "knowledge" -> "KNOWLEDGE";
            case "condition" -> "CONDITION";
            case "http", "http_tool" -> "HTTP_TOOL";
            case "end" -> "END";
            default -> type.toUpperCase();
        };
    }

    /**
     * 从兼容字段中读取节点引用。
     *
     * @param node JSON 节点
     * @param primary 首选字段
     * @param fallback 兼容字段
     * @return 文本值
     */
    private String firstText(JsonNode node, String primary, String fallback) {
        String value = node.path(primary).asString("");
        return value.isBlank() ? node.path(fallback).asString("") : value;
    }

    /**
     * 读取可缺省文本。
     *
     * @param value JSON 值
     * @param defaultValue 默认值
     * @return 文本值
     */
    private String textOrDefault(JsonNode value, String defaultValue) {
        return value.isString() && !value.asString().isBlank()
                ? value.asString()
                : defaultValue;
    }

    /**
     * 复制连接索引为不可变结构。
     *
     * @param source 原始索引
     * @return 不可变连接索引
     */
    private Map<String, List<Edge>> immutableEdgeMap(Map<String, List<Edge>> source) {
        Map<String, List<Edge>> result = new HashMap<>();
        source.forEach((nodeId, edges) -> result.put(nodeId, List.copyOf(edges)));
        return Map.copyOf(result);
    }

    /**
     * 创建稳定工作流执行异常。
     *
     * @param nodeId 节点标识
     * @param errorType 稳定错误类型
     * @param message 安全错误说明
     * @return 执行异常
     */
    private WorkflowExecutionException failed(
            String nodeId,
            String errorType,
            String message) {
        return new WorkflowExecutionException(nodeId, errorType, message);
    }

    @FunctionalInterface
    public interface NodeRunner {

        /**
         * 执行一个工作流节点。
         *
         * @param context 节点上下文
         * @param textDeltaConsumer 文本增量接收器
         * @return 节点输出
         * @throws Exception 节点执行失败
         */
        NodeResult run(
                NodeContext context,
                Consumer<String> textDeltaConsumer) throws Exception;
    }

    public record NodeContext(
            String nodeId,
            String nodeType,
            JsonNode config,
            Map<String, JsonNode> upstreamOutputs) {
    }

    public record NodeResult(
            JsonNode output,
            String selectedPort,
            List<JsonNode> citations) {

        /**
         * 复制引用集合，避免执行期间被调用方修改。
         */
        public NodeResult {
            citations = citations == null ? List.of() : List.copyOf(citations);
        }

        /**
         * 创建不选择条件端口且没有引用的普通节点结果。
         *
         * @param output 节点输出
         * @return 普通节点结果
         */
        public static NodeResult output(JsonNode output) {
            return new NodeResult(output, null, List.of());
        }
    }

    public record WorkflowResult(
            JsonNode finalOutput,
            Map<String, JsonNode> nodeOutputs) {
    }

    public record WorkflowEvent(
            String eventType,
            String nodeId,
            String nodeType,
            Instant startedAt,
            JsonNode output,
            String text,
            JsonNode citation,
            String errorType,
            String message,
            Long durationMs,
            NodeContext context) {

        /**
         * 创建节点开始事件。
         *
         * @param node 节点
         * @param startedAt 开始时间
         * @return 节点开始事件
         */
        private static WorkflowEvent started(
                Node node,
                Instant startedAt,
                NodeContext context) {
            return new WorkflowEvent(
                    "node_started",
                    node.id(),
                    node.type(),
                    startedAt,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    context);
        }

        /**
         * 创建节点输出事件。
         *
         * @param node 节点
         * @param output 节点输出
         * @param durationMs 耗时
         * @return 节点输出事件
         */
        private static WorkflowEvent output(Node node, JsonNode output, long durationMs) {
            return new WorkflowEvent(
                    "node_output",
                    node.id(),
                    node.type(),
                    null,
                    output,
                    null,
                    null,
                    null,
                    null,
                    durationMs,
                    null);
        }

        /**
         * 创建文本增量事件。
         *
         * @param node 节点
         * @param delta 文本增量
         * @return 文本增量事件
         */
        private static WorkflowEvent textDelta(Node node, String delta) {
            return new WorkflowEvent(
                    "text_delta",
                    node.id(),
                    node.type(),
                    null,
                    null,
                    delta,
                    null,
                    null,
                    null,
                    null,
                    null);
        }

        /**
         * 创建引用事件。
         *
         * @param node 节点
         * @param citation 引用
         * @return 引用事件
         */
        private static WorkflowEvent citation(Node node, JsonNode citation) {
            return new WorkflowEvent(
                    "citation",
                    node.id(),
                    node.type(),
                    null,
                    null,
                    null,
                    citation,
                    null,
                    null,
                    null,
                    null);
        }

        /**
         * 创建节点失败事件。
         *
         * @param node 节点
         * @param errorType 稳定错误类型
         * @param message 安全错误说明
         * @param durationMs 耗时
         * @return 节点失败事件
         */
        private static WorkflowEvent failed(
                Node node,
                String errorType,
                String message,
                long durationMs) {
            return new WorkflowEvent(
                    "node_failed",
                    node.id(),
                    node.type(),
                    null,
                    null,
                    null,
                    null,
                    errorType,
                    message,
                    durationMs,
                    null);
        }
    }

    public static final class WorkflowExecutionException extends RuntimeException {

        private final String nodeId;
        private final String errorType;

        /**
         * 创建带失败节点和稳定错误类型的执行异常。
         *
         * @param nodeId 节点标识
         * @param errorType 稳定错误类型
         * @param message 安全错误说明
         */
        public WorkflowExecutionException(
                String nodeId,
                String errorType,
                String message) {
            super(message);
            this.nodeId = nodeId;
            this.errorType = errorType;
        }

        /**
         * 返回失败节点标识。
         *
         * @return 节点标识
         */
        public String nodeId() {
            return nodeId;
        }

        /**
         * 返回稳定错误类型。
         *
         * @return 错误类型
         */
        public String errorType() {
            return errorType;
        }
    }

    private record Node(String id, String type, JsonNode config) {
    }

    private record Edge(
            String id,
            String sourceId,
            String targetId,
            String sourcePort) {
    }

    private record Graph(
            List<Node> topologicalNodes,
            Map<String, List<Edge>> incoming,
            Map<String, List<Edge>> outgoing) {
    }
}
