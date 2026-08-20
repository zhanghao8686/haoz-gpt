package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.AgentRepository.AgentRecord;
import com.haozgpt.module.agent.repository.ConversationAgentRepository;
import com.haozgpt.module.agent.repository.ToolSkillRepository;
import com.haozgpt.module.agent.service.AgentDraftService.AgentDraftCommand;
import com.haozgpt.module.agent.service.AgentDraftService.WorkflowDraftView;
import com.haozgpt.module.agent.workflow.WorkflowValidator;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.web.error.HaozGptProblemException;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class AgentDraftServiceTest {

    @Mock
    private AgentRepository repository;

    @Mock
    private ModelRuntimeConfigurationService modelConfigurationService;

    @Mock
    private ToolSkillRepository toolSkillRepository;

    @Mock
    private ToolSkillService toolSkillService;

    @Mock
    private KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi;

    @Mock
    private ConversationAgentRepository conversationAgentRepository;

    @Mock
    private ConversationAgentDraftService conversationAgentDraftService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private AgentDraftService service;

    /**
     * 创建每个测试使用的草稿服务。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new AgentDraftService(
                repository,
                toolSkillRepository,
                toolSkillService,
                knowledgeBaseAvailabilityApi,
                modelConfigurationService,
                new WorkflowValidator(),
                objectMapper,
                conversationAgentRepository,
                conversationAgentDraftService);
    }

    /**
     * 验证有效对话模型可以创建不绑定额外能力的最小 Agent 草稿。
     */
    @Test
    void createsMinimalAgentDraft() {
        when(modelConfigurationService.resolve(7L)).thenReturn(model(7L, "CHAT"));
        when(repository.createAgent(any(AgentRecord.class))).thenReturn(3L);
        when(repository.findAgent(3L)).thenReturn(Optional.of(agent(3L, 0L)));
        when(repository.findKnowledgeBaseIds(3L)).thenReturn(Set.of());
        when(repository.findLatestWorkflow(3L)).thenReturn(Optional.empty());

        var created = service.create(new AgentDraftCommand(
                "客服助手",
                "回答产品问题",
                7L,
                "只根据可靠信息回答",
                List.of()));

        assertThat(created.id()).isEqualTo(3L);
        assertThat(created.name()).isEqualTo("客服助手");
        assertThat(created.draftVersion()).isZero();
        assertThat(created.workflow()).isNull();
    }

    /**
     * 验证对话 Agent 调试直接委托对话草稿服务，不要求工作流草稿。
     */
    @Test
    void preparesConversationDraftWithoutWorkflowRecord() {
        AgentRecord conversationAgent = new AgentRecord(
                3L,
                "客服助手",
                "回答产品问题",
                "DRAFT",
                "CONVERSATION",
                7L,
                "回答问题",
                0L,
                OffsetDateTime.parse("2026-08-19T08:00:00Z"));
        AgentExecutionSnapshot snapshot = new AgentExecutionSnapshot(
                3L,
                "客服助手",
                "回答产品问题",
                7L,
                "回答问题",
                2L,
                1,
                objectMapper.readTree(
                        """
                        {
                          "schemaVersion":1,
                          "nodes":[
                            {"id":"conversation-start","type":"START","config":{}},
                            {"id":"conversation-end","type":"END","config":{}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"conversation-start",
                             "targetNodeId":"conversation-end"}
                          ]
                        }
                        """),
                "",
                Set.of(),
                Set.of(),
                "CONVERSATION",
                2L,
                AgentExecutionSnapshot.ConversationExperience.empty());
        when(repository.findAgent(3L)).thenReturn(Optional.of(conversationAgent));
        when(conversationAgentDraftService.prepareDraftRun(3L)).thenReturn(snapshot);

        assertThat(service.prepareDraftRun(3L)).isSameAs(snapshot);

        verify(conversationAgentDraftService).prepareDraftRun(3L);
        verify(repository, never()).findLatestWorkflow(3L);
    }

    /**
     * 验证未上线 Agent 可以归档，归档只更新状态。
     */
    @Test
    void archivesAgentWithoutCurrentPublication() {
        when(repository.findAgent(3L)).thenReturn(Optional.of(agent(3L, 2L)));
        when(repository.hasCurrentPublication(3L)).thenReturn(false);
        when(repository.archiveAgent(3L)).thenReturn(true);

        service.archive(3L);

        InOrder archiveOrder = inOrder(repository);
        archiveOrder.verify(repository).lockAgent(3L);
        archiveOrder.verify(repository).findAgent(3L);
        archiveOrder.verify(repository).hasCurrentPublication(3L);
        archiveOrder.verify(repository).archiveAgent(3L);
        verify(repository).archiveAgent(3L);
    }

    /**
     * 验证仍有线上版本时必须先下线再归档。
     */
    @Test
    void rejectsArchiveWhilePublicationIsOnline() {
        when(repository.findAgent(3L)).thenReturn(Optional.of(agent(3L, 2L)));
        when(repository.hasCurrentPublication(3L)).thenReturn(true);

        assertThatThrownBy(() -> service.archive(3L))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("agent-publication-active"));

        verify(repository).lockAgent(3L);
        verify(repository, never()).archiveAgent(3L);
    }

    /**
     * 验证非对话模型不能保存为 Agent 默认模型。
     */
    @Test
    void rejectsNonChatModelReference() {
        when(modelConfigurationService.resolve(7L)).thenReturn(model(7L, "EMBEDDING"));

        assertThatThrownBy(() -> service.create(new AgentDraftCommand(
                "客服助手",
                null,
                7L,
                "回答问题",
                List.of())))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("只能引用可用的对话模型");

        verify(repository, never()).createAgent(any());
    }

    /**
     * 验证不存在或归档的知识库不能绑定到 Agent 草稿。
     */
    @Test
    void rejectsUnavailableKnowledgeBaseReference() {
        when(modelConfigurationService.resolve(7L)).thenReturn(model(7L, "CHAT"));
        when(knowledgeBaseAvailabilityApi.findAvailableKnowledgeBaseIds(Set.of(11L, 12L)))
                .thenReturn(Set.of(11L));

        assertThatThrownBy(() -> service.create(new AgentDraftCommand(
                "客服助手",
                null,
                7L,
                "回答问题",
                List.of(11L, 12L))))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("知识库 12 不存在或不可用");

        verify(repository, never()).createAgent(any());
    }

    /**
     * 验证每次保存工作流都会写入新的版本化 JSON，旧版本不会被覆盖。
     */
    @Test
    void savesWorkflowAsNewJsonVersion() {
        when(repository.findAgent(3L)).thenReturn(Optional.of(agent(3L, 1L)));
        when(repository.findKnowledgeBaseIds(3L)).thenReturn(Set.of(11L));
        when(knowledgeBaseAvailabilityApi.findAvailableKnowledgeBaseIds(Set.of(11L)))
                .thenReturn(Set.of(11L));
        when(repository.reserveNextWorkflowVersion(3L)).thenReturn(2L);
        when(modelConfigurationService.resolve(7L)).thenReturn(model(7L, "CHAT"));
        JsonNode workflow = objectMapper.readTree(validWorkflow());

        WorkflowDraftView saved = service.saveWorkflow(3L, workflow);

        assertThat(saved.version()).isEqualTo(2L);
        assertThat(saved.schemaVersion()).isEqualTo(1);
        assertThat(saved.workflow()).isEqualTo(workflow);
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).saveWorkflow(eq(3L), eq(2L), eq(1), jsonCaptor.capture());
        assertThat(objectMapper.readTree(jsonCaptor.getValue())).isEqualTo(workflow);
    }

    /**
     * 验证工作流中的模型覆盖仍需引用有效对话模型。
     */
    @Test
    void rejectsInvalidWorkflowModelReference() {
        when(repository.findAgent(3L)).thenReturn(Optional.of(agent(3L, 1L)));
        when(repository.findKnowledgeBaseIds(3L)).thenReturn(Set.of(11L));
        when(modelConfigurationService.resolve(7L)).thenReturn(model(7L, "CHAT"));
        when(modelConfigurationService.resolve(9L)).thenReturn(model(9L, "RERANK"));
        JsonNode workflow = objectMapper.readTree(validWorkflow().replace(
                "\"modelConfigId\":7",
                "\"modelConfigId\":9"));

        assertThatThrownBy(() -> service.saveWorkflow(3L, workflow))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("模型 9 只能引用可用的对话模型");

        verify(repository, never()).reserveNextWorkflowVersion(anyLong());
    }

    /**
     * 验证知识节点的 Rerank 引用必须指向可用的重排模型。
     */
    @Test
    void rejectsInvalidWorkflowRerankModelReference() {
        when(repository.findAgent(3L)).thenReturn(Optional.of(agent(3L, 1L)));
        when(repository.findKnowledgeBaseIds(3L)).thenReturn(Set.of(11L));
        when(knowledgeBaseAvailabilityApi.findAvailableKnowledgeBaseIds(Set.of(11L)))
                .thenReturn(Set.of(11L));
        when(modelConfigurationService.resolve(7L)).thenReturn(model(7L, "CHAT"));
        when(modelConfigurationService.resolve(10L)).thenReturn(model(10L, "CHAT"));
        JsonNode workflow = objectMapper.readTree(validWorkflow().replace(
                "\"retrievalMode\":\"HYBRID\"",
                "\"retrievalMode\":\"HYBRID\",\"rerankModelConfigId\":10"));

        assertThatThrownBy(() -> service.saveWorkflow(3L, workflow))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("模型 10 只能引用可用的重排模型");

        verify(repository, never()).reserveNextWorkflowVersion(anyLong());
    }

    /**
     * 验证 HTTP 工具节点必须引用当前 Agent 已绑定的可用工具。
     */
    @Test
    void rejectsUnavailableWorkflowToolReference() {
        when(repository.findAgent(3L)).thenReturn(Optional.of(agent(3L, 1L)));
        when(repository.findKnowledgeBaseIds(3L)).thenReturn(Set.of());
        when(modelConfigurationService.resolve(7L)).thenReturn(model(7L, "CHAT"));
        when(toolSkillRepository.findBoundEnabledToolIds(3L, Set.of(21L))).thenReturn(Set.of());
        when(toolSkillService.resolveBoundSkillCapabilities(3L))
                .thenReturn(new ToolSkillService.SkillRuntimeCapabilities(
                        "",
                        Set.of(),
                        Set.of()));
        JsonNode workflow = objectMapper.readTree(
                """
                {
                  "schemaVersion":1,
                  "nodes":[
                    {"id":"start","type":"START","config":{}},
                    {"id":"tool","type":"HTTP_TOOL","config":{"toolId":21}},
                    {"id":"end","type":"END","config":{}}
                  ],
                  "edges":[
                    {"id":"e1","sourceNodeId":"start","targetNodeId":"tool"},
                    {"id":"e2","sourceNodeId":"tool","targetNodeId":"end"}
                  ]
                }
                """);

        assertThatThrownBy(() -> service.saveWorkflow(3L, workflow))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("工具 21 未绑定到当前 Agent 或不可用");

        verify(repository, never()).reserveNextWorkflowVersion(anyLong());
    }

    /**
     * 验证绑定技能声明的工具可以被工作流节点引用。
     */
    @Test
    void allowsWorkflowToolDeclaredByBoundSkill() {
        when(repository.findAgent(3L)).thenReturn(Optional.of(agent(3L, 1L)));
        when(repository.findKnowledgeBaseIds(3L)).thenReturn(Set.of());
        when(modelConfigurationService.resolve(7L)).thenReturn(model(7L, "CHAT"));
        when(toolSkillRepository.findBoundEnabledToolIds(3L, Set.of(21L))).thenReturn(Set.of());
        when(toolSkillService.resolveBoundSkillCapabilities(3L))
                .thenReturn(new ToolSkillService.SkillRuntimeCapabilities(
                        "",
                        Set.of(),
                        Set.of(21L)));
        when(repository.reserveNextWorkflowVersion(3L)).thenReturn(2L);
        JsonNode workflow = objectMapper.readTree(
                """
                {
                  "schemaVersion":1,
                  "nodes":[
                    {"id":"start","type":"START","config":{}},
                    {"id":"tool","type":"HTTP_TOOL","config":{"toolId":21}},
                    {"id":"end","type":"END","config":{}}
                  ],
                  "edges":[
                    {"id":"e1","sourceNodeId":"start","targetNodeId":"tool"},
                    {"id":"e2","sourceNodeId":"tool","targetNodeId":"end"}
                  ]
                }
                """);

        WorkflowDraftView saved = service.saveWorkflow(3L, workflow);

        assertThat(saved.version()).isEqualTo(2L);
        verify(repository).saveWorkflow(eq(3L), eq(2L), eq(1), any(String.class));
    }

    /**
     * 创建测试模型运行配置。
     *
     * @param id 模型主键
     * @param capability 模型能力
     * @return 模型运行配置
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

    /**
     * 创建测试 Agent 记录。
     *
     * @param id Agent 主键
     * @param draftVersion 草稿版本
     * @return Agent 记录
     */
    private AgentRecord agent(long id, long draftVersion) {
        return new AgentRecord(
                id,
                "客服助手",
                "回答产品问题",
                "DRAFT",
                7L,
                "只根据可靠信息回答",
                draftVersion,
                OffsetDateTime.parse("2026-08-18T06:30:00Z"));
    }

    /**
     * 创建用于保存测试的最小合法工作流。
     *
     * @return 工作流 JSON
     */
    private String validWorkflow() {
        return """
                {
                  "schemaVersion": 1,
                  "nodes": [
                    {"id":"start","type":"START","config":{}},
                    {"id":"knowledge","type":"KNOWLEDGE",
                     "config":{"knowledgeBaseIds":[11],"retrievalMode":"HYBRID"}},
                    {"id":"llm","type":"LLM",
                     "config":{"modelConfigId":7,"prompt":"回答问题","temperature":0.3}},
                    {"id":"end","type":"END","config":{}}
                  ],
                  "edges": [
                    {"id":"e1","sourceNodeId":"start","sourcePort":"output","targetNodeId":"knowledge","targetPort":"input"},
                    {"id":"e2","sourceNodeId":"knowledge","sourcePort":"output","targetNodeId":"llm","targetPort":"input"},
                    {"id":"e3","sourceNodeId":"llm","sourcePort":"output","targetNodeId":"end","targetPort":"input"}
                  ]
                }
                """;
    }
}
