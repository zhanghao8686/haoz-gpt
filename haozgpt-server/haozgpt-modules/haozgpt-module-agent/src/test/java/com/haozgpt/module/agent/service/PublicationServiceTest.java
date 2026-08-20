package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.PublicationRepository;
import com.haozgpt.module.agent.repository.PublicationRepository.ApiTokenRecord;
import com.haozgpt.module.agent.repository.PublicationRepository.PublicationRecord;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.ConversationExperience;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

class PublicationServiceTest {

    @Mock
    private AgentDraftService agentDraftService;

    @Mock
    private PublicationRepository repository;

    @Mock
    private OperateLogRecorder operateLogRecorder;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PublicationService service;

    /**
     * 创建发布服务和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new PublicationService(
                agentDraftService,
                repository,
                objectMapper,
                operateLogRecorder);
    }

    /**
     * 验证发布保存完整运行快照并使用 Agent 内递增版本。
     */
    @Test
    void publishesImmutableRuntimeSnapshotWithNextVersion() {
        AgentExecutionSnapshot snapshot = snapshot("旧提示词", 4L);
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot);
        when(repository.nextVersionNo(3L)).thenReturn(2L);
        when(repository.createPublication(
                        org.mockito.ArgumentMatchers.eq(3L),
                        org.mockito.ArgumentMatchers.eq(2L),
                        org.mockito.ArgumentMatchers.eq(4L),
                        org.mockito.ArgumentMatchers.eq(1),
                        anyString()))
                .thenAnswer(invocation -> new PublicationRecord(
                        9L,
                        3L,
                        2L,
                        4L,
                        1,
                        invocation.getArgument(4),
                        "PUBLISHED",
                        Instant.parse("2026-08-12T06:00:00Z")));

        var published = service.publish(3L);

        assertThat(published.versionNo()).isEqualTo(2L);
        InOrder publicationOrder = inOrder(repository, agentDraftService);
        publicationOrder.verify(repository).lockAgent(3L);
        publicationOrder.verify(agentDraftService).prepareDraftRun(3L);
        ArgumentCaptor<String> snapshotCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).createPublication(
                org.mockito.ArgumentMatchers.eq(3L),
                org.mockito.ArgumentMatchers.eq(2L),
                org.mockito.ArgumentMatchers.eq(4L),
                org.mockito.ArgumentMatchers.eq(1),
                snapshotCaptor.capture());
        assertThat(snapshotCaptor.getValue())
                .contains("\"systemPrompt\":\"旧提示词\"")
                .contains("\"skillPrompt\":\"技能提示词\"")
                .contains("\"knowledgeBaseIds\":[11]")
                .contains("\"toolIds\":[21]");
    }

    /**
     * 验证对话 Agent 发布视图返回类型、开场白、预设问题和草稿版本。
     */
    @Test
    void exposesConversationExperienceFromPublishedSnapshot() {
        AgentExecutionSnapshot snapshot = new AgentExecutionSnapshot(
                3L,
                "客服助手",
                "回答产品问题",
                7L,
                "回答问题",
                5L,
                1,
                objectMapper.readTree(
                        """
                        {
                          "schemaVersion":1,
                          "nodes":[
                            {"id":"start","type":"START","config":{}},
                            {"id":"end","type":"END","config":{}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"start","targetNodeId":"end"}
                          ]
                        }
                        """),
                "",
                Set.of(),
                Set.of(),
                "CONVERSATION",
                5L,
                new ConversationExperience("你好", List.of("如何退款？")));
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot);
        when(repository.nextVersionNo(3L)).thenReturn(1L);
        when(repository.createPublication(
                        org.mockito.ArgumentMatchers.eq(3L),
                        org.mockito.ArgumentMatchers.eq(1L),
                        org.mockito.ArgumentMatchers.eq(5L),
                        org.mockito.ArgumentMatchers.eq(1),
                        anyString()))
                .thenAnswer(invocation -> new PublicationRecord(
                        9L,
                        3L,
                        1L,
                        5L,
                        1,
                        invocation.getArgument(4),
                        "PUBLISHED",
                        Instant.parse("2026-08-19T08:00:00Z")));

        var published = service.publish(3L);

        assertThat(published.agentType()).isEqualTo("CONVERSATION");
        assertThat(published.openingMessage()).isEqualTo("你好");
        assertThat(published.suggestedQuestions()).containsExactly("如何退款？");
        assertThat(published.draftVersion()).isEqualTo(5L);
    }

    /**
     * 验证旧发布快照缺少类型字段时仍按工作流 Agent 读取。
     */
    @Test
    void readsLegacySnapshotAsWorkflowAgent() {
        String legacySnapshot =
                """
                {
                  "agentId":3,
                  "agentName":"旧工作流",
                  "description":null,
                  "modelConfigId":7,
                  "systemPrompt":"回答问题",
                  "workflowVersion":4,
                  "schemaVersion":1,
                  "workflow":{
                    "schemaVersion":1,
                    "nodes":[
                      {"id":"start","type":"START","config":{}},
                      {"id":"end","type":"END","config":{}}
                    ],
                    "edges":[
                      {"id":"e1","sourceNodeId":"start","targetNodeId":"end"}
                    ]
                  },
                  "skillPrompt":"",
                  "knowledgeBaseIds":[],
                  "toolIds":[]
                }
                """;
        when(repository.findCurrentPublication(3L))
                .thenReturn(java.util.Optional.of(new PublicationRecord(
                        9L,
                        3L,
                        1L,
                        4L,
                        1,
                        legacySnapshot,
                        "PUBLISHED",
                        Instant.parse("2026-08-19T08:00:00Z"))));

        var published = service.getCurrentPublication(3L);

        assertThat(published.agentType()).isEqualTo("WORKFLOW");
        assertThat(published.draftVersion()).isEqualTo(4L);
        assertThat(published.suggestedQuestions()).isEmpty();
    }

    /**
     * 验证草稿校验失败时仍先锁定 Agent，但不会切换当前发布版本。
     */
    @Test
    void keepsCurrentPublicationWhenDraftValidationFails() {
        when(agentDraftService.prepareDraftRun(3L)).thenThrow(new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "agent-reference-invalid",
                "Agent 引用无效",
                "模型不可用"));

        assertThatThrownBy(() -> service.publish(3L))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("publication-invalid"));

        verify(repository).lockAgent(3L);
        verify(repository, never()).createPublication(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyInt(),
                anyString());
    }

    /**
     * 验证 API Token 明文只由创建结果返回，仓储只接收摘要。
     */
    @Test
    void storesOnlyApiTokenDigestAndAuthorizesPublishedAgent() {
        PublicationRecord publication = publication(snapshot("线上提示词", 4L));
        when(repository.findCurrentPublication(3L)).thenReturn(java.util.Optional.of(publication));
        when(repository.createApiToken(
                        org.mockito.ArgumentMatchers.eq(3L),
                        org.mockito.ArgumentMatchers.eq("默认密钥"),
                        anyString(),
                        anyString()))
                .thenAnswer(invocation -> new ApiTokenRecord(
                        8L,
                        3L,
                        "默认密钥",
                        invocation.getArgument(2),
                        invocation.getArgument(3),
                        "ACTIVE",
                        Instant.parse("2026-08-12T06:00:00Z"),
                        null));

        var created = service.createApiToken(3L, "默认密钥");

        assertThat(created.token()).startsWith("hzg_");
        ArgumentCaptor<String> digestCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).createApiToken(
                org.mockito.ArgumentMatchers.eq(3L),
                org.mockito.ArgumentMatchers.eq("默认密钥"),
                anyString(),
                digestCaptor.capture());
        assertThat(digestCaptor.getValue())
                .hasSize(64)
                .doesNotContain(created.token());

        when(repository.findActiveTokenByDigest(digestCaptor.getValue()))
                .thenReturn(java.util.Optional.of(new ApiTokenRecord(
                        8L,
                        3L,
                        "默认密钥",
                        created.prefix(),
                        digestCaptor.getValue(),
                        "ACTIVE",
                        Instant.parse("2026-08-12T06:00:00Z"),
                        null)));

        assertThat(service.authorizePublishedRun(3L, "Bearer " + created.token()))
                .extracting(execution -> execution.snapshot().systemPrompt())
                .isEqualTo("线上提示词");
    }

    /**
     * 验证撤销或未知 Token 会立即拒绝开放调用。
     */
    @Test
    void rejectsRevokedApiToken() {
        when(repository.findActiveTokenByDigest(anyString()))
                .thenReturn(java.util.Optional.empty());

        assertThatThrownBy(() -> service.authorizePublishedRun(3L, "Bearer hzg_revoked"))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("api-token-invalid"));
    }

    /**
     * 验证下线只关闭当前发布版本，并记录操作审计。
     */
    @Test
    void takesCurrentPublicationOffline() {
        when(repository.offlineCurrentPublication(3L)).thenReturn(true);

        service.offline(3L);

        verify(repository).offlineCurrentPublication(3L);
        verify(operateLogRecorder).recordSuccess(
                "AGENT_OFFLINE",
                "AGENT",
                3L,
                java.util.Map.of());
    }

    /**
     * 验证没有线上版本时不能伪装下线成功。
     */
    @Test
    void rejectsOfflineWhenNoCurrentPublicationExists() {
        when(repository.offlineCurrentPublication(3L)).thenReturn(false);

        assertThatThrownBy(() -> service.offline(3L))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("publication-not-found"));
    }

    /**
     * 创建测试执行快照。
     *
     * @param systemPrompt 系统提示词
     * @param workflowVersion 草稿版本
     * @return 执行快照
     */
    private AgentExecutionSnapshot snapshot(String systemPrompt, long workflowVersion) {
        return new AgentExecutionSnapshot(
                3L,
                "客服助手",
                "回答产品问题",
                7L,
                systemPrompt,
                workflowVersion,
                1,
                objectMapper.readTree(
                        """
                        {
                          "schemaVersion":1,
                          "nodes":[
                            {"id":"start","type":"START","config":{}},
                            {"id":"end","type":"END","config":{}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"start","targetNodeId":"end"}
                          ]
                        }
                        """),
                "技能提示词",
                Set.of(11L),
                Set.of(21L));
    }

    /**
     * 创建当前线上发布记录。
     *
     * @param snapshot 执行快照
     * @return 发布记录
     */
    private PublicationRecord publication(AgentExecutionSnapshot snapshot) {
        return new PublicationRecord(
                9L,
                3L,
                1L,
                snapshot.workflowVersion(),
                snapshot.schemaVersion(),
                objectMapper.writeValueAsString(snapshot),
                "PUBLISHED",
                Instant.parse("2026-08-12T06:00:00Z"));
    }
}
