package com.haozgpt.module.agent.workflow;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.web.error.HaozGptProblemException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

class WorkflowValidatorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final WorkflowValidator validator = new WorkflowValidator();

    /**
     * 验证包含六类节点和条件分支的合法 DAG 可以保存。
     */
    @Test
    void acceptsWorkflowWithAllSupportedNodeTypes() {
        assertThatCode(() -> validator.validate(read(validWorkflow())))
                .doesNotThrowAnyException();
    }

    /**
     * 验证节点 ID 重复时返回具体错误。
     */
    @Test
    void rejectsDuplicateNodeIds() {
        assertInvalid(
                validWorkflow().replace("\"id\":\"end\"", "\"id\":\"start\""),
                "节点 ID 重复");
    }

    /**
     * 验证工作流缺少开始节点时返回具体错误。
     */
    @Test
    void rejectsMissingStartNode() {
        assertInvalid(
                validWorkflow().replace("\"type\":\"START\"", "\"type\":\"LLM\""),
                "必须有且只有一个开始节点");
    }

    /**
     * 验证工作流缺少结束节点时返回具体错误。
     */
    @Test
    void rejectsMissingEndNode() {
        assertInvalid(
                validWorkflow().replace("\"type\":\"END\"", "\"type\":\"LLM\""),
                "至少有一个结束节点");
    }

    /**
     * 验证连线引用不存在节点时返回连线标识。
     */
    @Test
    void rejectsBrokenEdgeReference() {
        assertInvalid(
                validWorkflow().replace("\"targetNodeId\":\"knowledge\"", "\"targetNodeId\":\"missing\""),
                "连线 e1");
    }

    /**
     * 验证从开始节点不可达的节点会被拒绝。
     */
    @Test
    void rejectsUnreachableNode() {
        ObjectNode workflow = read(validWorkflow()).asObject();
        workflow.withArray("edges")
                .removeIf(edge -> "e4".equals(edge.path("id").asString()));

        assertInvalid(workflow, "节点 http 不可达");
    }

    /**
     * 验证形成回路的工作流会被拒绝。
     */
    @Test
    void rejectsCycle() {
        String workflow = validWorkflow().replace(
                """
                {"id":"e6","sourceNodeId":"llm","sourcePort":"output","targetNodeId":"end","targetPort":"input"}
                """,
                """
                {"id":"e6","sourceNodeId":"llm","sourcePort":"output","targetNodeId":"condition","targetPort":"input"}
                """);

        assertInvalid(workflow, "工作流不能包含循环");
    }

    /**
     * 验证六类节点都执行各自的参数边界校验。
     *
     * @param nodeType 节点类型
     * @param config 节点配置
     * @param expectedDetail 预期错误说明
     */
    @ParameterizedTest
    @MethodSource("invalidNodeParameters")
    void rejectsInvalidParametersForEachNodeType(
            String nodeType,
            String config,
            String expectedDetail) {
        ObjectNode workflow = read(validWorkflow()).asObject();
        for (JsonNode node : workflow.path("nodes")) {
            if (nodeType.equals(node.path("type").asString())) {
                node.asObject().set("config", read(config));
            }
        }

        assertInvalid(workflow, expectedDetail);
    }

    /**
     * 提供六类节点的非法参数样例。
     *
     * @return 非法参数
     */
    private static Stream<Arguments> invalidNodeParameters() {
        return Stream.of(
                Arguments.of("START", "[]", "START 节点配置必须是对象"),
                Arguments.of(
                        "LLM",
                        "{\"modelConfigId\":7,\"temperature\":3}",
                        "LLM 节点温度必须在 0 到 2 之间"),
                Arguments.of(
                        "KNOWLEDGE",
                        "{\"knowledgeBaseIds\":[],\"retrievalMode\":\"HYBRID\"}",
                        "KNOWLEDGE 节点至少选择一个知识库"),
                Arguments.of(
                        "KNOWLEDGE",
                        "{\"knowledgeBaseIds\":[11],\"queryOptimization\":\"yes\"}",
                        "KNOWLEDGE 节点问题优化设置必须是布尔值"),
                Arguments.of(
                        "KNOWLEDGE",
                        "{\"knowledgeBaseIds\":[11],\"topK\":0}",
                        "KNOWLEDGE 节点 TopK 必须在 1 到 100 之间"),
                Arguments.of(
                        "KNOWLEDGE",
                        "{\"knowledgeBaseIds\":[11],\"minimumRelevance\":1.1}",
                        "KNOWLEDGE 节点最低相关度必须在 0 到 1 之间"),
                Arguments.of(
                        "KNOWLEDGE",
                        "{\"knowledgeBaseIds\":[11],\"sortStrategy\":\"RANDOM\"}",
                        "KNOWLEDGE 节点排序策略不受支持"),
                Arguments.of(
                        "KNOWLEDGE",
                        """
                        {
                          "knowledgeBaseIds":[11],
                          "knowledgeBindings":[{
                            "knowledgeBaseId":12,
                            "enabled":true,
                            "weight":1,
                            "priority":0,
                            "filterExpression":{}
                          }]
                        }
                        """,
                        "KNOWLEDGE 节点绑定必须属于所选知识库"),
                Arguments.of(
                        "KNOWLEDGE",
                        """
                        {
                          "knowledgeBaseIds":[11],
                          "knowledgeBindings":[{
                            "knowledgeBaseId":11,
                            "enabled":true,
                            "weight":1,
                            "priority":0,
                            "filterExpression":{"fileNames":[""]}
                          }]
                        }
                        """,
                        "fileNames 必须是不重复的非空文本"),
                Arguments.of(
                        "CONDITION",
                        "{\"field\":\"status\",\"value\":\"ok\"}",
                        "CONDITION 节点操作符不能为空"),
                Arguments.of("HTTP_TOOL", "{\"toolId\":0}", "HTTP_TOOL 节点工具主键必须为正数"),
                Arguments.of("END", "{\"outputTemplate\":7}", "END 节点输出模板必须是文本"));
    }

    /**
     * 断言工作流校验失败并返回稳定错误。
     *
     * @param json 工作流 JSON
     * @param expectedDetail 预期错误说明
     */
    private void assertInvalid(String json, String expectedDetail) {
        assertInvalid(read(json), expectedDetail);
    }

    /**
     * 断言结构化工作流校验失败并返回稳定错误。
     *
     * @param workflow 工作流 JSON
     * @param expectedDetail 预期错误说明
     */
    private void assertInvalid(JsonNode workflow, String expectedDetail) {
        assertThatThrownBy(() -> validator.validate(workflow))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining(expectedDetail)
                .extracting(exception -> ((HaozGptProblemException) exception).type())
                .isEqualTo("workflow-invalid");
    }

    /**
     * 解析测试 JSON。
     *
     * @param json JSON 文本
     * @return JSON 节点
     */
    private JsonNode read(String json) {
        return objectMapper.readTree(json);
    }

    /**
     * 创建覆盖六类节点的合法工作流。
     *
     * @return 工作流 JSON
     */
    private String validWorkflow() {
        return """
                {
                  "schemaVersion": 1,
                  "nodes": [
                    {"id":"start","type":"START","name":"开始","position":{"x":0,"y":0},"config":{}},
                    {"id":"knowledge","type":"KNOWLEDGE","name":"检索","position":{"x":100,"y":0},
                     "config":{"knowledgeBaseIds":[11],"retrievalMode":"HYBRID","citationTokenBudget":3000}},
                    {"id":"condition","type":"CONDITION","name":"判断","position":{"x":200,"y":0},
                     "config":{"field":"knowledge.status","operator":"EQUALS","value":"AVAILABLE"}},
                    {"id":"llm","type":"LLM","name":"回答","position":{"x":300,"y":0},
                     "config":{"modelConfigId":7,"prompt":"回答问题","temperature":0.3,"stream":true}},
                    {"id":"http","type":"HTTP_TOOL","name":"工具","position":{"x":300,"y":100},
                     "config":{"toolId":99}},
                    {"id":"end","type":"END","name":"结束","position":{"x":400,"y":0},
                     "config":{"outputTemplate":"{{llm.output}}"}}
                  ],
                  "edges": [
                    {"id":"e1","sourceNodeId":"start","sourcePort":"output","targetNodeId":"knowledge","targetPort":"input"},
                    {"id":"e2","sourceNodeId":"knowledge","sourcePort":"output","targetNodeId":"condition","targetPort":"input"},
                    {"id":"e3","sourceNodeId":"condition","sourcePort":"true","targetNodeId":"llm","targetPort":"input"},
                    {"id":"e4","sourceNodeId":"condition","sourcePort":"false","targetNodeId":"http","targetPort":"input"},
                    {"id":"e5","sourceNodeId":"http","sourcePort":"output","targetNodeId":"end","targetPort":"input"},
                    {"id":"e6","sourceNodeId":"llm","sourcePort":"output","targetNodeId":"end","targetPort":"input"}
                  ]
                }
                """;
    }
}
