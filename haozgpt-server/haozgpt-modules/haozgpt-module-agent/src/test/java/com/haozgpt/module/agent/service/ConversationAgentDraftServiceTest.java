package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.AgentRepository.KnowledgeBindingRecord;
import com.haozgpt.module.agent.repository.AgentRepository.AgentRecord;
import com.haozgpt.module.agent.repository.ConversationAgentRepository;
import com.haozgpt.module.agent.repository.ConversationAgentRepository.ConversationDraftCommand;
import com.haozgpt.module.agent.repository.ConversationAgentRepository.ConversationDraftRecord;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.IntentRouteDefinition;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.ToolBindingConfiguration;
import com.haozgpt.module.agent.service.ConversationAgentDraftService.ConversationAgentDraftCommand;
import com.haozgpt.module.agent.service.ConversationAgentDraftService.KnowledgeBindingCommand;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi.KnowledgeBaseSummary;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import com.haozgpt.web.error.HaozGptProblemException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

class ConversationAgentDraftServiceTest {

    @Mock
    private AgentRepository agentRepository;

    @Mock
    private ConversationAgentRepository conversationRepository;

    @Mock
    private KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi;

    @Mock
    private ModelRuntimeConfigurationService modelConfigurationService;

    @Mock
    private ObjectStorage objectStorage;

    @Mock
    private IntentRoutingService intentRoutingService;

    @Mock
    private ToolSkillService toolSkillService;

    private ConversationAgentDraftService service;

    /**
     * 创建每个测试使用的对话草稿服务。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        ObjectMapper objectMapper = new ObjectMapper();
        when(toolSkillService.resolveBoundSkillCapabilities(org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(new ToolSkillService.SkillRuntimeCapabilities(
                        "",
                        Set.of(),
                        Set.of()));
        service = new ConversationAgentDraftService(
                agentRepository,
                conversationRepository,
                knowledgeBaseAvailabilityApi,
                modelConfigurationService,
                objectStorage,
                objectMapper,
                new ConversationExecutionPlanFactory(objectMapper),
                intentRoutingService,
                toolSkillService);
    }

    /**
     * 验证一次事务保存公共配置、知识库和对话专属配置，并递增草稿版本。
     */
    @Test
    void savesCompleteConversationDraftAfterLockingAgent() {
        AgentRecord existing = agent(3L, "旧名称", 7L);
        AgentRecord updated = new AgentRecord(
                3L,
                "客服助手",
                "回答产品问题",
                "DRAFT",
                "CONVERSATION",
                true,
                "MINIO",
                "haozgpt",
                "avatars/3.png",
                8L,
                "只根据可靠资料回答",
                0L,
                OffsetDateTime.parse("2026-08-19T08:05:00Z"));
        when(agentRepository.findAgent(3L)).thenReturn(
                Optional.of(existing),
                Optional.of(updated));
        when(modelConfigurationService.resolve(8L)).thenReturn(model(8L, "CHAT"));
        when(modelConfigurationService.resolve(9L)).thenReturn(model(9L, "RERANK"));
        when(knowledgeBaseAvailabilityApi.findAvailableKnowledgeBases(Set.of(11L)))
                .thenReturn(List.of(new KnowledgeBaseSummary(11L, 101L)));
        when(agentRepository.findKnowledgeBaseIds(3L)).thenReturn(Set.of(11L));
        when(agentRepository.findKnowledgeBindings(3L)).thenReturn(List.of(
                new KnowledgeBindingRecord(
                        11L, true, new BigDecimal("2.0000"), 10,
                        "{\"schemaVersion\":1,\"documentIds\":[21]}")));
        when(conversationRepository.findDraft(3L)).thenReturn(Optional.of(new ConversationDraftRecord(
                3L,
                2L,
                "你好，我能帮你查询产品资料。",
                "[\"如何退款？\"]",
                "HYBRID",
                new BigDecimal("0.35"),
                1800,
                9L,
                true,
                new BigDecimal("0.700"),
                12,
                6,
                "PRIORITY_WEIGHTED",
                OffsetDateTime.parse("2026-08-19T08:00:00Z"),
                OffsetDateTime.parse("2026-08-19T08:05:00Z"))));
        when(objectStorage.metadata("haozgpt", "avatars/3.png"))
                .thenReturn(new StoredObject(
                        StorageType.MINIO,
                        "haozgpt",
                        "avatars/3.png",
                        "image/png",
                        128,
                        "etag"));

        var result = service.update(3L, command());

        assertThat(result.draftVersion()).isEqualTo(2L);
        assertThat(result.agentType()).isEqualTo("CONVERSATION");
        assertThat(result.knowledgeBaseIds()).containsExactly(11L);
        assertThat(result.suggestedQuestions()).containsExactly("如何退款？");
        assertThat(result.temperature()).isEqualByComparingTo("0.700");
        assertThat(result.contextMessageCount()).isEqualTo(12);
        assertThat(result.topK()).isEqualTo(6);
        assertThat(result.sortStrategy()).isEqualTo("PRIORITY_WEIGHTED");
        assertThat(result.knowledgeBindings()).singleElement()
                .satisfies(binding -> {
                    assertThat(binding.knowledgeBaseId()).isEqualTo(11L);
                    assertThat(binding.weight()).isEqualByComparingTo("2.0000");
                    assertThat(binding.priority()).isEqualTo(10);
                });
        assertThat(result.avatarObjectKey()).isEqualTo("avatars/3.png");

        InOrder order = inOrder(agentRepository, conversationRepository);
        order.verify(agentRepository).lockAgent(3L);
        order.verify(agentRepository).findAgent(3L);
        order.verify(conversationRepository).createDefaultDraft(3L);
        order.verify(agentRepository).updateAgent(org.mockito.ArgumentMatchers.any());
        order.verify(agentRepository).replaceKnowledgeBindings(
                org.mockito.ArgumentMatchers.eq(3L),
                org.mockito.ArgumentMatchers.anyList());
        ArgumentCaptor<ConversationDraftCommand> commandCaptor =
                ArgumentCaptor.forClass(ConversationDraftCommand.class);
        order.verify(conversationRepository).updateDraft(commandCaptor.capture());
        assertThat(commandCaptor.getValue().suggestedQuestionsJson())
                .isEqualTo("[\"如何退款？\"]");
        assertThat(commandCaptor.getValue().temperature()).isEqualByComparingTo("0.700");
        assertThat(commandCaptor.getValue().contextMessageCount()).isEqualTo(12);
        assertThat(commandCaptor.getValue().topK()).isEqualTo(6);
        assertThat(commandCaptor.getValue().sortStrategy())
                .isEqualTo("PRIORITY_WEIGHTED");
        verify(objectStorage).metadata("haozgpt", "avatars/3.png");
    }

    /**
     * 验证保存多知识库绑定时拒绝不同 Embedding 模型。
     */
    @Test
    void rejectsBindingsWithDifferentEmbeddingModels() {
        when(agentRepository.findAgent(3L))
                .thenReturn(Optional.of(agent(3L, "客服助手", 7L)));
        when(conversationRepository.findDraft(3L))
                .thenReturn(Optional.of(currentDraft()));
        when(modelConfigurationService.resolve(8L)).thenReturn(model(8L, "CHAT"));
        when(modelConfigurationService.resolve(9L)).thenReturn(model(9L, "RERANK"));
        when(knowledgeBaseAvailabilityApi.findAvailableKnowledgeBases(Set.of(11L, 12L)))
                .thenReturn(List.of(
                        new KnowledgeBaseSummary(11L, 101L),
                        new KnowledgeBaseSummary(12L, 102L)));
        ConversationAgentDraftCommand command = command(List.of(
                binding(11L, 1, "1.0000"),
                binding(12L, 0, "1.0000")));

        assertThatThrownBy(() -> service.update(3L, command))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("conversation-draft-invalid"));

        verify(agentRepository, never()).replaceKnowledgeBindings(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyList());
    }

    /**
     * 验证工作流 Agent 不能通过对话草稿接口读取或保存。
     */
    @Test
    void rejectsWorkflowAgent() {
        when(agentRepository.findAgent(3L)).thenReturn(Optional.of(new AgentRecord(
                3L,
                "流程助手",
                null,
                "DRAFT",
                "WORKFLOW",
                7L,
                "回答问题",
                1L,
                OffsetDateTime.parse("2026-08-19T08:00:00Z"))));

        assertThatThrownBy(() -> service.get(3L))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("agent-type-mismatch"));

        verify(conversationRepository, never()).createDefaultDraft(3L);
    }

    /**
     * 验证阈值、引用预算和预设问题越界时返回稳定配置错误。
     */
    @Test
    void rejectsInvalidRetrievalConfiguration() {
        when(agentRepository.findAgent(3L)).thenReturn(Optional.of(agent(3L, "客服助手", 7L)));
        ConversationAgentDraftCommand invalid = new ConversationAgentDraftCommand(
                "客服助手",
                null,
                7L,
                "回答问题",
                List.of(),
                null,
                List.of(),
                "HYBRID",
                new BigDecimal("1.01"),
                3001,
                null,
                false,
                null,
                null,
                null,
                new BigDecimal("2.01"),
                101);

        assertThatThrownBy(() -> service.update(3L, invalid))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("conversation-draft-invalid"));

        verify(agentRepository).lockAgent(3L);
        verify(agentRepository, never()).updateAgent(org.mockito.ArgumentMatchers.any());
        verify(conversationRepository, never()).updateDraft(org.mockito.ArgumentMatchers.any());
    }

    /**
     * 验证草稿运行快照固化意图路由和知识未命中策略。
     */
    @Test
    void snapshotsIntentRoutesAndFallbackPolicy() {
        when(agentRepository.findAgent(3L))
                .thenReturn(Optional.of(agent(3L, "客服助手", 7L)));
        when(conversationRepository.findDraft(3L)).thenReturn(Optional.of(
                new ConversationDraftRecord(
                        3L,
                        4L,
                        "你好",
                        "[]",
                        "HYBRID",
                        null,
                        3000,
                        null,
                        false,
                        new BigDecimal("0.300"),
                        6,
                        5,
                        "SCORE",
                        true,
                        8L,
                        "STRICT_KNOWLEDGE",
                        "暂无可靠知识",
                        OffsetDateTime.parse("2026-08-20T08:00:00Z"),
                        OffsetDateTime.parse("2026-08-20T08:05:00Z"))));
        when(agentRepository.findKnowledgeBindings(3L)).thenReturn(List.of());
        IntentRouteDefinition route = new IntentRouteDefinition(
                9L,
                "PAYROLL",
                "薪资咨询",
                null,
                "RULE",
                new ObjectMapper().readTree(
                        "{\"schemaVersion\":1,\"keywords\":[\"发薪\"]}"),
                "KNOWLEDGE_QA",
                new ObjectMapper().createObjectNode(),
                10,
                true,
                false);
        when(intentRoutingService.snapshotRoutes(3L)).thenReturn(List.of(route));
        ToolBindingConfiguration toolBinding = new ToolBindingConfiguration(
                21L,
                "订单查询",
                "BUSINESS_API",
                "HIGH",
                "EACH_CALL",
                0);
        when(toolSkillService.resolveExecutionToolBindings(3L, Set.of()))
                .thenReturn(List.of(toolBinding));

        AgentExecutionSnapshot snapshot = service.prepareDraftRun(3L);

        assertThat(snapshot.routingConfiguration().enabled()).isTrue();
        assertThat(snapshot.routingConfiguration().modelConfigId()).isEqualTo(8L);
        assertThat(snapshot.routingConfiguration().fallbackPolicy())
                .isEqualTo("STRICT_KNOWLEDGE");
        assertThat(snapshot.routingConfiguration().fallbackMessage())
                .isEqualTo("暂无可靠知识");
        assertThat(snapshot.routingConfiguration().routes()).containsExactly(route);
        assertThat(snapshot.toolBindings()).containsExactly(toolBinding);
        assertThat(snapshot.toolIds()).containsExactly(21L);
    }

    /**
     * 创建有效的对话草稿命令。
     *
     * @return 对话草稿命令
     */
    private ConversationAgentDraftCommand command() {
        return command(List.of(binding(11L, 10, "2.0000")));
    }

    /**
     * 创建带指定知识库绑定的有效命令。
     *
     * @param bindings 知识库绑定
     * @return 对话草稿命令
     */
    private ConversationAgentDraftCommand command(List<KnowledgeBindingCommand> bindings) {
        return new ConversationAgentDraftCommand(
                "客服助手",
                "回答产品问题",
                8L,
                "只根据可靠资料回答",
                List.of(11L),
                "你好，我能帮你查询产品资料。",
                List.of("如何退款？"),
                "HYBRID",
                new BigDecimal("0.35"),
                1800,
                9L,
                true,
                "MINIO",
                "haozgpt",
                "avatars/3.png",
                new BigDecimal("0.700"),
                12,
                6,
                "PRIORITY_WEIGHTED",
                bindings);
    }

    /**
     * 创建知识库绑定命令。
     *
     * @param knowledgeBaseId 知识库主键
     * @param priority 优先级
     * @param weight 权重
     * @return 绑定命令
     */
    private KnowledgeBindingCommand binding(
            long knowledgeBaseId,
            int priority,
            String weight) {
        ObjectNode filter = new ObjectMapper().createObjectNode().put("schemaVersion", 1);
        filter.putArray("documentIds").add(21L);
        return new KnowledgeBindingCommand(
                knowledgeBaseId,
                true,
                new BigDecimal(weight),
                priority,
                filter);
    }

    /**
     * 创建当前持久化草稿。
     *
     * @return 当前草稿
     */
    private ConversationDraftRecord currentDraft() {
        return new ConversationDraftRecord(
                3L,
                1L,
                null,
                "[]",
                "HYBRID",
                null,
                3000,
                null,
                false,
                new BigDecimal("0.300"),
                6,
                null,
                "SCORE",
                OffsetDateTime.parse("2026-08-19T08:00:00Z"),
                OffsetDateTime.parse("2026-08-19T08:00:00Z"));
    }

    /**
     * 创建测试 Agent。
     *
     * @param id Agent 主键
     * @param name Agent 名称
     * @param modelConfigId 模型主键
     * @return Agent 记录
     */
    private AgentRecord agent(long id, String name, long modelConfigId) {
        return new AgentRecord(
                id,
                name,
                "回答产品问题",
                "DRAFT",
                "CONVERSATION",
                modelConfigId,
                "只根据可靠资料回答",
                0L,
                OffsetDateTime.parse("2026-08-19T08:00:00Z"));
    }

    /**
     * 创建测试模型运行配置。
     *
     * @param id 模型主键
     * @param capability 模型能力
     * @return 模型配置
     */
    private ModelRuntimeConfiguration model(long id, String capability) {
        return new ModelRuntimeConfiguration(
                id,
                "OPENAI_COMPATIBLE",
                capability,
                "https://models.example.com/v1",
                "test-key",
                "test-model",
                null,
                null,
                Map.of());
    }
}
