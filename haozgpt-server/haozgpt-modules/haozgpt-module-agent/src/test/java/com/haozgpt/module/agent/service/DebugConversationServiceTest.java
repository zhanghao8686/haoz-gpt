package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.entity.AgentConversationEntity;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper.DebugConversationRow;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper.PortalMessageRow;
import com.haozgpt.module.system.api.ArchiveReferenceGuardApi;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

class DebugConversationServiceTest {

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    @Mock
    private AgentDraftService agentDraftService;

    @Mock
    private AgentRunService agentRunService;

    @Mock
    private AgentConversationMapper conversationMapper;

    @Mock
    private AgentMessageMapper messageMapper;

    @Mock
    private ArchiveReferenceGuardApi archiveReferenceGuardApi;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private DebugConversationService service;

    /**
     * 创建调试会话服务和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new DebugConversationService(
                currentAdministratorApi,
                agentDraftService,
                agentRunService,
                conversationMapper,
                messageMapper,
                archiveReferenceGuardApi,
                objectMapper);
    }

    /**
     * 验证创建调试会话时保存当前管理员、草稿版本和调试场景。
     */
    @Test
    void createsOwnedDebugConversationFromCurrentDraft() {
        AgentExecutionSnapshot snapshot = snapshot(6L);
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot);
        OffsetDateTime createdAt = OffsetDateTime.parse("2026-08-19T08:00:00Z");
        doAnswer(invocation -> {
            AgentConversationEntity entity = invocation.getArgument(0);
            entity.setId(17L);
            entity.setCreatedAt(createdAt);
            entity.setUpdatedAt(createdAt);
            return 1;
        }).when(conversationMapper).insert(any(AgentConversationEntity.class));

        var result = service.create(3L);

        ArgumentCaptor<AgentConversationEntity> conversationCaptor =
                ArgumentCaptor.forClass(AgentConversationEntity.class);
        verify(conversationMapper).insert(conversationCaptor.capture());
        AgentConversationEntity conversation = conversationCaptor.getValue();
        assertThat(conversation.getAgentId()).isEqualTo(3L);
        assertThat(conversation.getWorkflowSource()).isEqualTo("DRAFT");
        assertThat(conversation.getWorkflowVersion()).isEqualTo(6L);
        assertThat(conversation.getConversationScope()).isEqualTo("DEBUG");
        assertThat(conversation.getOwnerUserId()).isEqualTo(7L);
        assertThat(conversation.getSessionId()).isNotBlank();
        assertThat(result.id()).isEqualTo(17L);
        assertThat(result.draftVersion()).isEqualTo(6L);
        assertThat(result.createdAt()).isEqualTo(createdAt);
    }

    /**
     * 验证刷新恢复时返回消息运行状态和引用快照。
     */
    @Test
    void restoresMessagesRunStateAndCitations() {
        OffsetDateTime createdAt = OffsetDateTime.parse("2026-08-19T08:00:00Z");
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(conversationMapper.selectOwnedDebugConversation(3L, 17L, 7L))
                .thenReturn(conversation(5L));
        when(messageMapper.selectPortalMessages(17L)).thenReturn(List.of(
                new PortalMessageRow(
                        31L,
                        "ASSISTANT",
                        "请查看产品手册。",
                        createdAt,
                        41L,
                        """
                        [{"documentId":11,"chunkId":21,"fileName":"产品手册.pdf"}]
                        """,
                        "completed",
                        "request-1")));

        var result = service.get(3L, 17L);

        assertThat(result.draftVersion()).isEqualTo(5L);
        assertThat(result.messages()).singleElement().satisfies(message -> {
            assertThat(message.runId()).isEqualTo(41L);
            assertThat(message.status()).isEqualTo("completed");
            assertThat(message.requestId()).isEqualTo("request-1");
            assertThat(message.citations().get(0).path("documentId").asLong())
                    .isEqualTo(11L);
        });
    }

    /**
     * 验证无权访问其他管理员调试会话时统一返回不存在。
     */
    @Test
    void hidesForeignDebugConversation() {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(8L);
        when(conversationMapper.selectOwnedDebugConversation(3L, 17L, 8L))
                .thenReturn(null);

        assertThatThrownBy(() -> service.get(3L, 17L))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("debug-conversation-not-found"));

        verify(messageMapper, never()).selectPortalMessages(17L);
    }

    /**
     * 验证删除自己的空闲调试会话时保留运行审计并删除会话。
     */
    @Test
    void deletesOwnedIdleConversation() {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(conversationMapper.selectOwnedDebugConversationForUpdate(3L, 17L, 7L))
                .thenReturn(conversation(5L));
        when(conversationMapper.hasRunningRun(17L)).thenReturn(false);

        service.delete(3L, 17L);

        verify(conversationMapper).deleteById(17L);
    }

    /**
     * 验证调试会话仍被冷存储归档子记录引用时拒绝物理删除。
     */
    @Test
    void rejectsDeletingDebugConversationReferencedByArchivedResources() {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(conversationMapper.selectOwnedDebugConversationForUpdate(3L, 17L, 7L))
                .thenReturn(conversation(5L));
        when(conversationMapper.hasRunningRun(17L)).thenReturn(false);
        when(archiveReferenceGuardApi.hasExternalReferences(
                "AGENT_CONVERSATION",
                "17")).thenReturn(true);

        assertThatThrownBy(() -> service.delete(3L, 17L))
                .isInstanceOfSatisfying(
                        HaozGptProblemException.class,
                        exception -> assertThat(exception.type())
                                .isEqualTo("conversation-archive-reference"));

        verify(conversationMapper, never()).deleteById(17L);
    }

    /**
     * 验证同一调试会话已有运行时拒绝删除和再次运行。
     */
    @Test
    void rejectsOperationsWhileConversationIsRunning() {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(conversationMapper.selectOwnedDebugConversationForUpdate(3L, 17L, 7L))
                .thenReturn(conversation(5L));
        when(conversationMapper.hasRunningRun(17L)).thenReturn(true);

        assertThatThrownBy(() -> service.delete(3L, 17L))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("conversation-run-active"));
        assertThatThrownBy(() -> service.startRun(
                        3L,
                        17L,
                        "如何退款？",
                        "request-1"))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("conversation-run-active"));

        verify(agentDraftService, never()).prepareDraftRun(3L);
        verify(conversationMapper, never()).deleteById(17L);
    }

    /**
     * 验证会话版本和实际运行使用同一份已准备草稿快照。
     */
    @Test
    void usesSamePreparedSnapshotForConversationVersionAndRun() {
        AgentExecutionSnapshot snapshot = snapshot(6L);
        DebugConversationRow conversation = new DebugConversationRow(
                17L,
                "已有对话",
                3L,
                "客服助手",
                5L,
                "debug-session",
                7L,
                "DEBUG",
                OffsetDateTime.parse("2026-08-19T08:00:00Z"),
                OffsetDateTime.parse("2026-08-19T08:10:00Z"));
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(conversationMapper.selectOwnedDebugConversationForUpdate(3L, 17L, 7L))
                .thenReturn(conversation);
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot);
        when(messageMapper.selectCount(any())).thenReturn(1L);
        SseEmitter emitter = mock(SseEmitter.class);
        when(agentRunService.startDebugConversationRun(
                        eq(snapshot),
                        eq(17L),
                        eq("如何退款？"),
                        eq("debug-session"),
                        eq("request-1")))
                .thenReturn(emitter);

        service.startRun(3L, 17L, "如何退款？", "request-1");

        verify(agentDraftService, times(1)).prepareDraftRun(3L);
        verify(conversationMapper).updateDebugDraftVersion(17L, 6L);
        verify(agentRunService).startDebugConversationRun(
                snapshot,
                17L,
                "如何退款？",
                "debug-session",
                "request-1");
    }

    /**
     * 创建指定定义版本的测试快照。
     *
     * @param definitionVersion 对话草稿版本
     * @return 测试执行快照
     */
    private AgentExecutionSnapshot snapshot(long definitionVersion) {
        return new AgentExecutionSnapshot(
                3L,
                "客服助手",
                "回答产品问题",
                9L,
                "只依据可靠资料回答",
                definitionVersion,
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
                AgentType.CONVERSATION.name(),
                definitionVersion,
                AgentExecutionSnapshot.ConversationExperience.empty());
    }

    /**
     * 创建测试调试会话投影。
     *
     * @param draftVersion 草稿版本
     * @return 调试会话投影
     */
    private DebugConversationRow conversation(long draftVersion) {
        return new DebugConversationRow(
                17L,
                "已有对话",
                3L,
                "客服助手",
                draftVersion,
                "debug-session",
                7L,
                "DEBUG",
                OffsetDateTime.parse("2026-08-19T08:00:00Z"),
                OffsetDateTime.parse("2026-08-19T08:10:00Z"));
    }
}
