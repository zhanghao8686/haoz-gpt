package com.haozgpt.module.agent.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.module.agent.workflow.WorkflowExecutor.NodeResult;
import com.haozgpt.module.agent.workflow.WorkflowExecutor.WorkflowExecutionException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class WorkflowExecutorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final java.util.concurrent.ExecutorService nodeExecutor =
            Executors.newVirtualThreadPerTaskExecutor();
    private final WorkflowExecutor executor =
            new WorkflowExecutor(nodeExecutor, Duration.ofSeconds(2), Duration.ofSeconds(1));

    /**
     * 关闭测试使用的虚拟线程执行器。
     */
    @AfterEach
    void closeExecutor() {
        nodeExecutor.close();
    }

    /**
     * 验证执行器按拓扑顺序运行，并且条件节点只激活命中的分支。
     */
    @Test
    void executesOnlyMatchedConditionBranchInTopologicalOrder() {
        List<String> executedNodes = new ArrayList<>();
        List<String> eventTypes = new ArrayList<>();

        var result = executor.execute(
                objectMapper.readTree(conditionWorkflow()),
                (context, textDeltaConsumer) -> {
                    executedNodes.add(context.nodeId());
                    if ("condition".equals(context.nodeId())) {
                        return new NodeResult(
                                objectMapper.createObjectNode().put("matched", true),
                                "true",
                                List.of());
                    }
                    return NodeResult.output(
                            objectMapper.createObjectNode().put("output", context.nodeId()));
                },
                event -> eventTypes.add(event.eventType()),
                () -> false);

        assertThat(executedNodes)
                .containsExactly("start", "condition", "accepted", "end");
        assertThat(result.finalOutput().path("output").asString()).isEqualTo("end");
        assertThat(eventTypes)
                .containsExactly(
                        "node_started", "node_output",
                        "node_started", "node_output",
                        "node_started", "node_output",
                        "node_started", "node_output");
    }

    /**
     * 验证任一节点失败后会记录失败节点并停止执行后续节点。
     */
    @Test
    void stopsAfterRequiredNodeFailure() {
        List<String> executedNodes = new ArrayList<>();
        List<String> eventTypes = new ArrayList<>();

        assertThatThrownBy(() -> executor.execute(
                        objectMapper.readTree(linearWorkflow()),
                        (context, textDeltaConsumer) -> {
                            executedNodes.add(context.nodeId());
                            if ("llm".equals(context.nodeId())) {
                                throw new IllegalStateException("secret-api-key");
                            }
                            return NodeResult.output(objectMapper.createObjectNode());
                        },
                        event -> eventTypes.add(event.eventType()),
                        () -> false))
                .isInstanceOf(WorkflowExecutionException.class)
                .satisfies(exception -> assertThat(
                                ((WorkflowExecutionException) exception).nodeId())
                        .isEqualTo("llm"));

        assertThat(executedNodes).containsExactly("start", "llm");
        assertThat(eventTypes).endsWith("node_failed");
    }

    /**
     * 验证节点超过期限时会失败，后续节点不会继续执行。
     */
    @Test
    void failsTimedOutNode() {
        WorkflowExecutor shortTimeoutExecutor = new WorkflowExecutor(
                nodeExecutor,
                Duration.ofSeconds(1),
                Duration.ofMillis(20));

        assertThatThrownBy(() -> shortTimeoutExecutor.execute(
                        objectMapper.readTree(linearWorkflow()),
                        (context, textDeltaConsumer) -> {
                            if ("llm".equals(context.nodeId())) {
                                Thread.sleep(200);
                            }
                            return NodeResult.output(objectMapper.createObjectNode());
                        },
                        event -> {
                        },
                        () -> false))
                .isInstanceOf(WorkflowExecutionException.class)
                .hasMessageContaining("超时");
    }

    /**
     * 验证模型流式文本在发送期间超过节点上限时立即失败并定位当前节点。
     */
    @Test
    void stopsStreamingWhenNodeOutputExceedsLimit() {
        String oversizedDelta = "a".repeat(256 * 1024 + 1);

        assertThatThrownBy(() -> executor.execute(
                        objectMapper.readTree(linearWorkflow()),
                        (context, textDeltaConsumer) -> {
                            if ("llm".equals(context.nodeId())) {
                                textDeltaConsumer.accept(oversizedDelta);
                            }
                            return NodeResult.output(objectMapper.createObjectNode());
                        },
                        event -> {
                        },
                        () -> false))
                .isInstanceOf(WorkflowExecutionException.class)
                .satisfies(exception -> {
                    WorkflowExecutionException workflowException =
                            (WorkflowExecutionException) exception;
                    assertThat(workflowException.nodeId()).isEqualTo("llm");
                    assertThat(workflowException.errorType())
                            .isEqualTo("workflow-node-output-too-large");
                });
    }

    /**
     * 验证客户端断开后会取消正在执行的节点任务。
     */
    @Test
    void cancelsRunningNodeAfterClientDisconnect() throws Exception {
        AtomicBoolean disconnected = new AtomicBoolean();
        AtomicBoolean interrupted = new AtomicBoolean();
        CountDownLatch nodeStarted = new CountDownLatch(1);
        Thread executionThread = Thread.ofVirtual().start(() -> assertThatThrownBy(
                        () -> executor.execute(
                                objectMapper.readTree(linearWorkflow()),
                                (context, textDeltaConsumer) -> {
                                    if ("llm".equals(context.nodeId())) {
                                        nodeStarted.countDown();
                                        try {
                                            Thread.sleep(Duration.ofSeconds(5));
                                        } catch (InterruptedException exception) {
                                            interrupted.set(true);
                                            throw exception;
                                        }
                                    }
                                    return NodeResult.output(objectMapper.createObjectNode());
                                },
                                event -> {
                                },
                                disconnected::get))
                .isInstanceOf(WorkflowExecutionException.class)
                .satisfies(exception -> assertThat(
                                ((WorkflowExecutionException) exception).errorType())
                        .isEqualTo("client-disconnected")));

        assertThat(nodeStarted.await(1, TimeUnit.SECONDS)).isTrue();
        disconnected.set(true);
        executionThread.join(1000);

        assertThat(executionThread.isAlive()).isFalse();
        assertThat(interrupted).isTrue();
    }

    /**
     * 创建包含条件分支的合法工作流。
     *
     * @return 工作流 JSON
     */
    private String conditionWorkflow() {
        return """
                {
                  "schemaVersion":1,
                  "nodes":[
                    {"id":"end","type":"END","config":{}},
                    {"id":"rejected","type":"END","config":{}},
                    {"id":"accepted","type":"LLM","config":{}},
                    {"id":"condition","type":"CONDITION","config":{}},
                    {"id":"start","type":"START","config":{}}
                  ],
                  "edges":[
                    {"id":"e1","sourceNodeId":"start","sourcePort":"output",
                     "targetNodeId":"condition","targetPort":"input"},
                    {"id":"e2","sourceNodeId":"condition","sourcePort":"true",
                     "targetNodeId":"accepted","targetPort":"input"},
                    {"id":"e3","sourceNodeId":"condition","sourcePort":"false",
                     "targetNodeId":"rejected","targetPort":"input"},
                    {"id":"e4","sourceNodeId":"accepted","sourcePort":"output",
                     "targetNodeId":"end","targetPort":"input"}
                  ]
                }
                """;
    }

    /**
     * 创建开始、模型和结束节点组成的合法工作流。
     *
     * @return 工作流 JSON
     */
    private String linearWorkflow() {
        return """
                {
                  "schemaVersion":1,
                  "nodes":[
                    {"id":"start","type":"START","config":{}},
                    {"id":"llm","type":"LLM","config":{}},
                    {"id":"end","type":"END","config":{}}
                  ],
                  "edges":[
                    {"id":"e1","sourceNodeId":"start","sourcePort":"output",
                     "targetNodeId":"llm","targetPort":"input"},
                    {"id":"e2","sourceNodeId":"llm","sourcePort":"output",
                     "targetNodeId":"end","targetPort":"input"}
                  ]
                }
                """;
    }
}
