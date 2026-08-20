package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.AgentRepository.AgentRecord;
import com.haozgpt.module.agent.repository.ConversationAgentRepository;
import com.haozgpt.module.agent.repository.ConversationAgentRepository.ConversationDraftCommand;
import com.haozgpt.module.agent.repository.ConversationAgentRepository.ConversationDraftRecord;
import com.haozgpt.module.agent.service.ConversationAgentDraftService.ConversationAgentDraftCommand;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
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

class ConversationAgentDraftServiceTest {

    @Mock
    private AgentRepository agentRepository;

    @Mock
    private ConversationAgentRepository conversationRepository;

    @Mock
    private KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi;

    @Mock
    private ModelRuntimeConfigurationService modelConfigurationService;

    private ConversationAgentDraftService service;

    /**
     * 创建每个测试使用的对话草稿服务。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        ObjectMapper objectMapper = new ObjectMapper();
        service = new ConversationAgentDraftService(
                agentRepository,
                conversationRepository,
                knowledgeBaseAvailabilityApi,
                modelConfigurationService,
                objectMapper,
                new ConversationExecutionPlanFactory(objectMapper));
    }

    /**
     * 验证一次事务保存公共配置、知识库和对话专属配置，并递增草稿版本。
     */
    @Test
    void savesCompleteConversationDraftAfterLockingAgent() {
        AgentRecord existing = agent(3L, "旧名称", 7L);
        AgentRecord updated = agent(3L, "客服助手", 8L);
        when(agentRepository.findAgent(3L)).thenReturn(
                Optional.of(existing),
                Optional.of(updated));
        when(modelConfigurationService.resolve(8L)).thenReturn(model(8L, "CHAT"));
        when(modelConfigurationService.resolve(9L)).thenReturn(model(9L, "RERANK"));
        when(knowledgeBaseAvailabilityApi.findAvailableKnowledgeBaseIds(Set.of(11L)))
                .thenReturn(Set.of(11L));
        when(agentRepository.findKnowledgeBaseIds(3L)).thenReturn(Set.of(11L));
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
                OffsetDateTime.parse("2026-08-19T08:00:00Z"),
                OffsetDateTime.parse("2026-08-19T08:05:00Z"))));

        var result = service.update(3L, command());

        assertThat(result.draftVersion()).isEqualTo(2L);
        assertThat(result.agentType()).isEqualTo("CONVERSATION");
        assertThat(result.knowledgeBaseIds()).containsExactly(11L);
        assertThat(result.suggestedQuestions()).containsExactly("如何退款？");

        InOrder order = inOrder(agentRepository, conversationRepository);
        order.verify(agentRepository).lockAgent(3L);
        order.verify(agentRepository).findAgent(3L);
        order.verify(conversationRepository).createDefaultDraft(3L);
        order.verify(agentRepository).updateAgent(org.mockito.ArgumentMatchers.any());
        order.verify(agentRepository).replaceKnowledgeBaseIds(3L, Set.of(11L));
        ArgumentCaptor<ConversationDraftCommand> commandCaptor =
                ArgumentCaptor.forClass(ConversationDraftCommand.class);
        order.verify(conversationRepository).updateDraft(commandCaptor.capture());
        assertThat(commandCaptor.getValue().suggestedQuestionsJson())
                .isEqualTo("[\"如何退款？\"]");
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
                false);

        assertThatThrownBy(() -> service.update(3L, invalid))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("conversation-draft-invalid"));

        verify(agentRepository).lockAgent(3L);
        verify(agentRepository, never()).updateAgent(org.mockito.ArgumentMatchers.any());
    }

    /**
     * 创建有效的对话草稿命令。
     *
     * @return 对话草稿命令
     */
    private ConversationAgentDraftCommand command() {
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
                true);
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
