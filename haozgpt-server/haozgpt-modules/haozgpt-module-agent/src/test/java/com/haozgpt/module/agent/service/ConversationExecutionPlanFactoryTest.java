package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.module.agent.service.ConversationAgentDraftService.ConversationAgentDraftView;
import com.haozgpt.module.agent.service.ConversationAgentDraftService.KnowledgeBindingView;
import com.haozgpt.module.agent.workflow.WorkflowValidator;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ConversationExecutionPlanFactoryTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConversationExecutionPlanFactory factory =
            new ConversationExecutionPlanFactory(objectMapper);
    private final WorkflowValidator validator = new WorkflowValidator();

    /**
     * 验证未绑定知识库时只生成开始、模型和结束节点。
     */
    @Test
    void createsDirectConversationPlanWithoutKnowledgeBase() {
        JsonNode workflow = factory.create(draft(List.of()));

        validator.validate(workflow);
        assertThat(nodeIds(workflow))
                .containsExactly(
                        "conversation-start",
                        "conversation-llm",
                        "conversation-end");
        assertThat(workflow.path("edges")).hasSize(2);
        assertThat(workflow.toString()).doesNotContain("conversation-knowledge");
    }

    /**
     * 验证绑定知识库时生成稳定知识节点并完整带入检索参数。
     */
    @Test
    void createsKnowledgeConversationPlanWithDraftParameters() {
        JsonNode workflow = factory.create(draft(List.of(11L, 12L)));

        validator.validate(workflow);
        assertThat(nodeIds(workflow))
                .containsExactly(
                        "conversation-start",
                        "conversation-knowledge",
                        "conversation-llm",
                        "conversation-end");
        JsonNode knowledge = findNode(workflow, "conversation-knowledge").path("config");
        assertThat(knowledge.path("knowledgeBaseIds"))
                .extracting(JsonNode::asLong)
                .containsExactly(11L, 12L);
        assertThat(knowledge.path("retrievalMode").asString()).isEqualTo("HYBRID");
        assertThat(knowledge.path("minimumRelevance").decimalValue())
                .isEqualByComparingTo("0.35");
        assertThat(knowledge.path("citationTokenBudget").asInt()).isEqualTo(1800);
        assertThat(knowledge.path("rerankModelConfigId").asLong()).isEqualTo(9L);
        assertThat(knowledge.path("queryOptimization").asBoolean()).isTrue();
        assertThat(knowledge.path("topK").asInt()).isEqualTo(6);
        assertThat(knowledge.path("sortStrategy").asString())
                .isEqualTo("PRIORITY_WEIGHTED");
        assertThat(knowledge.path("knowledgeBindings")).hasSize(2);
        assertThat(knowledge.path("knowledgeBindings").get(1).path("priority").asInt())
                .isEqualTo(10);
        JsonNode llm = findNode(workflow, "conversation-llm").path("config");
        assertThat(llm.path("temperature").decimalValue()).isEqualByComparingTo("0.700");
    }

    /**
     * 创建测试对话草稿。
     *
     * @param knowledgeBaseIds 知识库主键
     * @return 对话草稿
     */
    private ConversationAgentDraftView draft(List<Long> knowledgeBaseIds) {
        return new ConversationAgentDraftView(
                3L,
                "CONVERSATION",
                "客服助手",
                "回答产品问题",
                "DRAFT",
                true,
                null,
                null,
                null,
                7L,
                "只根据可靠资料回答",
                2L,
                knowledgeBaseIds,
                "你好，我能帮你查询产品资料。",
                List.of("如何退款？"),
                "HYBRID",
                new BigDecimal("0.35"),
                1800,
                9L,
                true,
                new BigDecimal("0.700"),
                12,
                6,
                "PRIORITY_WEIGHTED",
                List.of(
                        new KnowledgeBindingView(
                                11L, true, new BigDecimal("1.0000"), 0,
                                objectMapper.readTree("{\"schemaVersion\":1}")),
                        new KnowledgeBindingView(
                                12L, true, new BigDecimal("2.0000"), 10,
                                objectMapper.readTree("{\"schemaVersion\":1}"))),
                OffsetDateTime.parse("2026-08-19T08:00:00Z"));
    }

    /**
     * 读取计划节点 ID。
     *
     * @param workflow 执行计划
     * @return 节点 ID
     */
    private List<String> nodeIds(JsonNode workflow) {
        return java.util.stream.StreamSupport.stream(
                        workflow.path("nodes").spliterator(),
                        false)
                .map(node -> node.path("id").asString())
                .toList();
    }

    /**
     * 按 ID 查询计划节点。
     *
     * @param workflow 执行计划
     * @param nodeId 节点 ID
     * @return 节点
     */
    private JsonNode findNode(JsonNode workflow, String nodeId) {
        return java.util.stream.StreamSupport.stream(
                        workflow.path("nodes").spliterator(),
                        false)
                .filter(node -> nodeId.equals(node.path("id").asString()))
                .findFirst()
                .orElseThrow();
    }
}
