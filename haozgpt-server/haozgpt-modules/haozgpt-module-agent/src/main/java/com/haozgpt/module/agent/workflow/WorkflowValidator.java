package com.haozgpt.module.agent.workflow;

import com.haozgpt.web.error.HaozGptProblemException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class WorkflowValidator {

    private static final Set<String> NODE_TYPES =
            Set.of("START", "LLM", "KNOWLEDGE", "CONDITION", "HTTP_TOOL", "END");
    private static final Set<String> RETRIEVAL_MODES =
            Set.of("SEMANTIC", "KEYWORD", "HYBRID");
    private static final Set<String> SORT_STRATEGIES =
            Set.of("SCORE", "PRIORITY_WEIGHTED");
    private static final Set<String> KNOWLEDGE_FILTER_FIELDS =
            Set.of("schemaVersion", "documentIds", "fileNames");
    private static final Set<String> CONDITION_OPERATORS =
            Set.of("EQUALS", "NOT_EQUALS", "CONTAINS", "EXISTS");

    /**
     * 校验工作流节点、参数、连线、可达性和无环约束。
     *
     * @param workflow 工作流 JSON
     */
    public void validate(JsonNode workflow) {
        if (workflow == null || !workflow.isObject()) {
            throw invalid("工作流必须是 JSON 对象");
        }
        if (workflow.path("schemaVersion").asInt(-1) != 1) {
            throw invalid("工作流结构版本必须为 1");
        }
        JsonNode nodes = workflow.path("nodes");
        JsonNode edges = workflow.path("edges");
        if (!nodes.isArray() || nodes.isEmpty()) {
            throw invalid("工作流至少包含一个节点");
        }
        if (!edges.isArray()) {
            throw invalid("工作流连线必须是数组");
        }

        Map<String, NodeDefinition> nodeById = readNodes(nodes);
        validateStartAndEnd(nodeById.values());
        List<EdgeDefinition> edgeDefinitions = readEdges(edges, nodeById);
        validateReachability(nodeById, edgeDefinitions);
        validateAcyclic(nodeById, edgeDefinitions);
    }

    /**
     * 读取节点并校验 ID、类型和参数。
     *
     * @param nodes 节点数组
     * @return 节点索引
     */
    private Map<String, NodeDefinition> readNodes(JsonNode nodes) {
        Map<String, NodeDefinition> nodeById = new HashMap<>();
        for (JsonNode node : nodes) {
            String nodeId = requiredText(node.path("id"), "节点 ID 不能为空");
            if (nodeId.length() > 100) {
                throw invalid("节点 ID 不能超过 100 个字符");
            }
            if (nodeById.containsKey(nodeId)) {
                throw invalid("节点 ID 重复：" + nodeId);
            }
            String nodeType = normalizedNodeType(node);
            JsonNode config = node.has("config")
                    ? node.path("config")
                    : node.path("data").path("config");
            validateNodeConfig(nodeId, nodeType, config);
            nodeById.put(nodeId, new NodeDefinition(nodeId, nodeType));
        }
        return Map.copyOf(nodeById);
    }

    /**
     * 校验开始和结束节点数量。
     *
     * @param nodes 节点集合
     */
    private void validateStartAndEnd(Iterable<NodeDefinition> nodes) {
        int startCount = 0;
        int endCount = 0;
        for (NodeDefinition node : nodes) {
            if ("START".equals(node.type())) {
                startCount++;
            }
            if ("END".equals(node.type())) {
                endCount++;
            }
        }
        if (startCount != 1) {
            throw invalid("工作流必须有且只有一个开始节点");
        }
        if (endCount == 0) {
            throw invalid("工作流至少有一个结束节点");
        }
    }

    /**
     * 读取连线并校验节点引用、端口和重复连接。
     *
     * @param edges 连线数组
     * @param nodeById 节点索引
     * @return 连线列表
     */
    private List<EdgeDefinition> readEdges(
            JsonNode edges,
            Map<String, NodeDefinition> nodeById) {
        List<EdgeDefinition> definitions = new ArrayList<>();
        Set<String> edgeIds = new HashSet<>();
        Set<String> connections = new HashSet<>();
        for (JsonNode edge : edges) {
            String edgeId = requiredText(edge.path("id"), "连线 ID 不能为空");
            if (!edgeIds.add(edgeId)) {
                throw invalid("连线 ID 重复：" + edgeId);
            }
            String sourceId = firstText(edge, "sourceNodeId", "source");
            String targetId = firstText(edge, "targetNodeId", "target");
            NodeDefinition source = nodeById.get(sourceId);
            NodeDefinition target = nodeById.get(targetId);
            if (source == null || target == null) {
                throw invalid("连线 " + edgeId + " 引用了不存在的节点");
            }
            String sourcePort = textOrDefault(edge.path("sourcePort"), "output");
            String targetPort = textOrDefault(edge.path("targetPort"), "input");
            validateSourcePort(edgeId, source, sourcePort);
            validateTargetPort(edgeId, target, targetPort);
            String connection = sourceId + "\u0000" + sourcePort + "\u0000"
                    + targetId + "\u0000" + targetPort;
            if (!connections.add(connection)) {
                throw invalid("连线重复：" + edgeId);
            }
            definitions.add(new EdgeDefinition(sourceId, targetId));
        }
        return List.copyOf(definitions);
    }

    /**
     * 校验所有节点都可以从开始节点到达。
     *
     * @param nodeById 节点索引
     * @param edges 连线列表
     */
    private void validateReachability(
            Map<String, NodeDefinition> nodeById,
            List<EdgeDefinition> edges) {
        String startId = nodeById.values().stream()
                .filter(node -> "START".equals(node.type()))
                .findFirst()
                .orElseThrow()
                .id();
        Map<String, List<String>> outgoing = outgoingEdges(nodeById.keySet(), edges);
        Set<String> reachable = new HashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        queue.add(startId);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (reachable.add(current)) {
                queue.addAll(outgoing.get(current));
            }
        }
        for (String nodeId : nodeById.keySet()) {
            if (!reachable.contains(nodeId)) {
                throw invalid("节点 " + nodeId + " 不可达");
            }
        }
    }

    /**
     * 使用入度消减验证工作流不包含循环。
     *
     * @param nodeById 节点索引
     * @param edges 连线列表
     */
    private void validateAcyclic(
            Map<String, NodeDefinition> nodeById,
            List<EdgeDefinition> edges) {
        Map<String, Integer> indegree = new HashMap<>();
        nodeById.keySet().forEach(nodeId -> indegree.put(nodeId, 0));
        for (EdgeDefinition edge : edges) {
            indegree.compute(edge.targetId(), (nodeId, value) -> value + 1);
        }
        Map<String, List<String>> outgoing = outgoingEdges(nodeById.keySet(), edges);
        ArrayDeque<String> ready = new ArrayDeque<>();
        indegree.forEach((nodeId, value) -> {
            if (value == 0) {
                ready.add(nodeId);
            }
        });
        int visited = 0;
        while (!ready.isEmpty()) {
            String current = ready.removeFirst();
            visited++;
            for (String target : outgoing.get(current)) {
                int remaining = indegree.compute(target, (nodeId, value) -> value - 1);
                if (remaining == 0) {
                    ready.add(target);
                }
            }
        }
        if (visited != nodeById.size()) {
            throw invalid("工作流不能包含循环");
        }
    }

    /**
     * 建立每个节点的后继节点列表。
     *
     * @param nodeIds 节点 ID
     * @param edges 连线列表
     * @return 后继节点索引
     */
    private Map<String, List<String>> outgoingEdges(
            Set<String> nodeIds,
            List<EdgeDefinition> edges) {
        Map<String, List<String>> outgoing = new HashMap<>();
        nodeIds.forEach(nodeId -> outgoing.put(nodeId, new ArrayList<>()));
        edges.forEach(edge -> outgoing.get(edge.sourceId()).add(edge.targetId()));
        return outgoing;
    }

    /**
     * 校验一种节点的参数。
     *
     * @param nodeId 节点 ID
     * @param nodeType 节点类型
     * @param config 节点配置
     */
    private void validateNodeConfig(String nodeId, String nodeType, JsonNode config) {
        if (!config.isObject()) {
            throw invalid(nodeType + " 节点配置必须是对象：" + nodeId);
        }
        switch (nodeType) {
            case "START" -> validateStartConfig(config);
            case "LLM" -> validateLlmConfig(config);
            case "KNOWLEDGE" -> validateKnowledgeConfig(config);
            case "CONDITION" -> validateConditionConfig(config);
            case "HTTP_TOOL" -> validateHttpToolConfig(config);
            case "END" -> validateEndConfig(config);
            default -> throw invalid("不支持的节点类型：" + nodeType);
        }
    }

    /**
     * 校验开始节点的可选输入变量。
     *
     * @param config 节点配置
     */
    private void validateStartConfig(JsonNode config) {
        if (config.has("inputVariables") && !config.path("inputVariables").isArray()) {
            throw invalid("START 节点输入变量必须是数组");
        }
    }

    /**
     * 校验 LLM 节点模型、提示词和温度参数。
     *
     * @param config 节点配置
     */
    private void validateLlmConfig(JsonNode config) {
        if (config.has("modelConfigId") && config.path("modelConfigId").asLong(0) <= 0) {
            throw invalid("LLM 节点模型主键必须为正数");
        }
        if (config.has("prompt") && !config.path("prompt").isString()) {
            throw invalid("LLM 节点提示词必须是文本");
        }
        if (config.has("temperature")) {
            JsonNode temperature = config.path("temperature");
            if (!temperature.isNumber()
                    || temperature.asDouble() < 0
                    || temperature.asDouble() > 2) {
                throw invalid("LLM 节点温度必须在 0 到 2 之间");
            }
        }
        if (config.has("stream") && !config.path("stream").isBoolean()) {
            throw invalid("LLM 节点流式设置必须是布尔值");
        }
    }

    /**
     * 校验知识检索节点的知识库、模式和引用预算。
     *
     * @param config 节点配置
     */
    private void validateKnowledgeConfig(JsonNode config) {
        JsonNode knowledgeBaseIds = config.path("knowledgeBaseIds");
        if (!knowledgeBaseIds.isArray() || knowledgeBaseIds.isEmpty()) {
            throw invalid("KNOWLEDGE 节点至少选择一个知识库");
        }
        Set<Long> uniqueIds = new HashSet<>();
        for (JsonNode knowledgeBaseId : knowledgeBaseIds) {
            long value = knowledgeBaseId.asLong(0);
            if (value <= 0 || !uniqueIds.add(value)) {
                throw invalid("KNOWLEDGE 节点知识库主键必须为不重复的正数");
            }
        }
        String retrievalMode =
                textOrDefault(config.path("retrievalMode"), "HYBRID").toUpperCase();
        if (!RETRIEVAL_MODES.contains(retrievalMode)) {
            throw invalid("KNOWLEDGE 节点检索模式不受支持");
        }
        if (config.has("citationTokenBudget")) {
            int budget = config.path("citationTokenBudget").asInt(0);
            if (budget <= 0 || budget > 3000) {
                throw invalid("KNOWLEDGE 节点引用预算必须在 1 到 3000 之间");
            }
        }
        if (config.has("rerankModelConfigId")
                && config.path("rerankModelConfigId").asLong(0) <= 0) {
            throw invalid("KNOWLEDGE 节点 Rerank 模型主键必须为正数");
        }
        if (config.has("queryOptimization")
                && !config.path("queryOptimization").isBoolean()) {
            throw invalid("KNOWLEDGE 节点问题优化设置必须是布尔值");
        }
        if (config.has("topK")) {
            JsonNode topK = config.path("topK");
            if (!topK.isIntegralNumber() || topK.asInt() < 1 || topK.asInt() > 100) {
                throw invalid("KNOWLEDGE 节点 TopK 必须在 1 到 100 之间");
            }
        }
        validateKnowledgeScore(config, "minimumRelevance");
        validateKnowledgeScore(config, "minimumScore");
        if (config.has("sortStrategy") && !config.path("sortStrategy").isString()) {
            throw invalid("KNOWLEDGE 节点排序策略必须是文本");
        }
        String sortStrategy =
                textOrDefault(config.path("sortStrategy"), "SCORE").toUpperCase();
        if (!SORT_STRATEGIES.contains(sortStrategy)) {
            throw invalid("KNOWLEDGE 节点排序策略不受支持");
        }
        validateKnowledgeBindings(config.path("knowledgeBindings"), uniqueIds);
    }

    /**
     * 校验知识节点的可选最低相关度。
     *
     * @param config 节点配置
     * @param fieldName 最低相关度字段名
     */
    private void validateKnowledgeScore(JsonNode config, String fieldName) {
        if (!config.has(fieldName)) {
            return;
        }
        JsonNode score = config.path(fieldName);
        if (!score.isNumber() || score.asDouble() < 0 || score.asDouble() > 1) {
            throw invalid("KNOWLEDGE 节点最低相关度必须在 0 到 1 之间");
        }
    }

    /**
     * 校验知识节点绑定的权重、优先级和过滤表达式。
     *
     * @param bindings 绑定数组
     * @param selectedKnowledgeBaseIds 节点所选知识库
     */
    private void validateKnowledgeBindings(
            JsonNode bindings,
            Set<Long> selectedKnowledgeBaseIds) {
        if (bindings.isMissingNode()) {
            return;
        }
        if (!bindings.isArray()) {
            throw invalid("KNOWLEDGE 节点知识库绑定必须是数组");
        }
        Set<Long> bindingIds = new HashSet<>();
        for (JsonNode binding : bindings) {
            if (!binding.isObject()) {
                throw invalid("KNOWLEDGE 节点知识库绑定必须是对象");
            }
            long knowledgeBaseId = binding.path("knowledgeBaseId").asLong(0);
            if (knowledgeBaseId <= 0 || !bindingIds.add(knowledgeBaseId)) {
                throw invalid("KNOWLEDGE 节点绑定主键必须是不重复的正数");
            }
            if (!selectedKnowledgeBaseIds.contains(knowledgeBaseId)) {
                throw invalid("KNOWLEDGE 节点绑定必须属于所选知识库");
            }
            if (binding.has("enabled") && !binding.path("enabled").isBoolean()) {
                throw invalid("KNOWLEDGE 节点绑定启停值必须是布尔值");
            }
            if (binding.has("weight")) {
                JsonNode weight = binding.path("weight");
                if (!weight.isNumber()
                        || weight.asDouble() <= 0
                        || weight.asDouble() > 100) {
                    throw invalid("KNOWLEDGE 节点绑定权重必须大于 0 且不超过 100");
                }
            }
            if (binding.has("priority") && !binding.path("priority").isIntegralNumber()) {
                throw invalid("KNOWLEDGE 节点绑定优先级必须是整数");
            }
            validateKnowledgeFilter(binding.path("filterExpression"));
        }
    }

    /**
     * 校验知识节点首期支持的过滤表达式。
     *
     * @param filterExpression 过滤表达式
     */
    private void validateKnowledgeFilter(JsonNode filterExpression) {
        if (filterExpression.isMissingNode()) {
            return;
        }
        if (!filterExpression.isObject()) {
            throw invalid("KNOWLEDGE 节点过滤条件必须是对象");
        }
        for (String field : filterExpression.propertyNames()) {
            if (!KNOWLEDGE_FILTER_FIELDS.contains(field)) {
                throw invalid("KNOWLEDGE 节点过滤条件包含不支持的字段：" + field);
            }
        }
        if (filterExpression.has("schemaVersion")) {
            JsonNode schemaVersion = filterExpression.path("schemaVersion");
            if (!schemaVersion.isIntegralNumber() || schemaVersion.asInt() != 1) {
                throw invalid("KNOWLEDGE 节点过滤条件 schemaVersion 只支持 1");
            }
        }
        validatePositiveLongArray(
                filterExpression.path("documentIds"),
                "documentIds");
        validateTextArray(
                filterExpression.path("fileNames"),
                "fileNames");
    }

    /**
     * 校验过滤条件中的正数主键数组。
     *
     * @param values JSON 数组
     * @param fieldName 字段名
     */
    private void validatePositiveLongArray(JsonNode values, String fieldName) {
        if (values.isMissingNode()) {
            return;
        }
        if (!values.isArray()) {
            throw invalid("KNOWLEDGE 节点过滤条件 " + fieldName + " 必须是数组");
        }
        Set<Long> ids = new HashSet<>();
        for (JsonNode value : values) {
            if (!value.isIntegralNumber()
                    || value.asLong() <= 0
                    || !ids.add(value.asLong())) {
                throw invalid(
                        "KNOWLEDGE 节点过滤条件 "
                                + fieldName
                                + " 必须是不重复的正数");
            }
        }
    }

    /**
     * 校验过滤条件中的非空文本数组。
     *
     * @param values JSON 数组
     * @param fieldName 字段名
     */
    private void validateTextArray(JsonNode values, String fieldName) {
        if (values.isMissingNode()) {
            return;
        }
        if (!values.isArray()) {
            throw invalid("KNOWLEDGE 节点过滤条件 " + fieldName + " 必须是数组");
        }
        Set<String> texts = new HashSet<>();
        for (JsonNode value : values) {
            String text = value.isString() ? value.asString().trim() : "";
            if (text.isEmpty() || text.length() > 255 || !texts.add(text)) {
                throw invalid(
                        "KNOWLEDGE 节点过滤条件 "
                                + fieldName
                                + " 必须是不重复的非空文本");
            }
        }
    }

    /**
     * 校验条件节点的字段、操作符和值。
     *
     * @param config 节点配置
     */
    private void validateConditionConfig(JsonNode config) {
        requiredText(config.path("field"), "CONDITION 节点字段不能为空");
        String operator =
                requiredText(config.path("operator"), "CONDITION 节点操作符不能为空")
                        .toUpperCase();
        if (!CONDITION_OPERATORS.contains(operator)) {
            throw invalid("CONDITION 节点操作符不受支持");
        }
        if (!"EXISTS".equals(operator) && !config.has("value")) {
            throw invalid("CONDITION 节点比较值不能为空");
        }
    }

    /**
     * 校验 HTTP 工具节点的工具主键，不在 Task 8 查询工具可用性。
     *
     * @param config 节点配置
     */
    private void validateHttpToolConfig(JsonNode config) {
        if (config.path("toolId").asLong(0) <= 0) {
            throw invalid("HTTP_TOOL 节点工具主键必须为正数");
        }
    }

    /**
     * 校验结束节点的可选输出模板。
     *
     * @param config 节点配置
     */
    private void validateEndConfig(JsonNode config) {
        if (config.has("outputTemplate") && !config.path("outputTemplate").isString()) {
            throw invalid("END 节点输出模板必须是文本");
        }
    }

    /**
     * 校验来源端口符合节点类型。
     *
     * @param edgeId 连线 ID
     * @param source 来源节点
     * @param sourcePort 来源端口
     */
    private void validateSourcePort(
            String edgeId,
            NodeDefinition source,
            String sourcePort) {
        Set<String> allowed = switch (source.type()) {
            case "START", "LLM", "KNOWLEDGE", "HTTP_TOOL" -> Set.of("output");
            case "CONDITION" -> Set.of("true", "false");
            case "END" -> Set.of();
            default -> Set.of();
        };
        if (!allowed.contains(sourcePort)) {
            throw invalid("连线 " + edgeId + " 的来源端口无效");
        }
    }

    /**
     * 校验目标端口符合节点类型。
     *
     * @param edgeId 连线 ID
     * @param target 目标节点
     * @param targetPort 目标端口
     */
    private void validateTargetPort(
            String edgeId,
            NodeDefinition target,
            String targetPort) {
        if ("START".equals(target.type()) || !"input".equals(targetPort)) {
            throw invalid("连线 " + edgeId + " 的目标端口无效");
        }
    }

    /**
     * 读取并规范化节点类型，兼容当前 Vue Flow 的 data.kind 字段。
     *
     * @param node 节点 JSON
     * @return 标准节点类型
     */
    private String normalizedNodeType(JsonNode node) {
        String rawType = node.path("type").asString("");
        if ("workflow".equalsIgnoreCase(rawType)) {
            rawType = node.path("data").path("kind").asString("");
        }
        String normalized = switch (rawType.toLowerCase()) {
            case "start" -> "START";
            case "llm" -> "LLM";
            case "knowledge" -> "KNOWLEDGE";
            case "condition" -> "CONDITION";
            case "http", "http_tool" -> "HTTP_TOOL";
            case "end" -> "END";
            default -> rawType.toUpperCase();
        };
        if (!NODE_TYPES.contains(normalized)) {
            throw invalid("不支持的节点类型：" + rawType);
        }
        return normalized;
    }

    /**
     * 从两个兼容字段中读取第一个非空文本。
     *
     * @param node JSON 节点
     * @param primary 首选字段
     * @param fallback 兼容字段
     * @return 文本值
     */
    private String firstText(JsonNode node, String primary, String fallback) {
        String value = node.path(primary).asString("");
        if (value.isBlank()) {
            value = node.path(fallback).asString("");
        }
        if (value.isBlank()) {
            throw invalid("连线节点引用不能为空");
        }
        return value;
    }

    /**
     * 读取必填文本。
     *
     * @param value JSON 值
     * @param detail 空值错误
     * @return 非空文本
     */
    private String requiredText(JsonNode value, String detail) {
        if (!value.isString() || value.asString().isBlank()) {
            throw invalid(detail);
        }
        return value.asString();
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
     * 创建稳定的工作流校验错误。
     *
     * @param detail 错误说明
     * @return 工作流错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "workflow-invalid",
                "工作流无效",
                detail);
    }

    private record NodeDefinition(String id, String type) {
    }

    private record EdgeDefinition(String sourceId, String targetId) {
    }
}
