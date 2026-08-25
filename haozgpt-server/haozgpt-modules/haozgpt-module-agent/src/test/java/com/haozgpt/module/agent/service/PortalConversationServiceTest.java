package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.ChannelRepository.ChannelRecord;
import com.haozgpt.module.agent.repository.entity.AgentConversationEntity;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper.PortalConversationRow;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper;
import com.haozgpt.module.agent.service.ChannelAccessGateway.ResolvedChannel;
import com.haozgpt.module.agent.service.AgentRunService.PortalRunStart;
import com.haozgpt.module.agent.service.PublicationService.PublishedExecution;
import com.haozgpt.module.agent.service.SpeechMessageAttachmentService.PreparedAudioInput;
import com.haozgpt.module.system.api.ArchiveReferenceGuardApi;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import java.time.OffsetDateTime;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

class PortalConversationServiceTest {

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    @Mock
    private PublicationService publicationService;

    @Mock
    private ChannelAccessGateway channelAccessGateway;

    @Mock
    private AgentRunService agentRunService;

    @Mock
    private AgentConversationMapper conversationMapper;

    @Mock
    private AgentMessageMapper messageMapper;

    @Mock
    private SpeechMessageAttachmentService speechMessageAttachmentService;

    @Mock
    private ArchiveReferenceGuardApi archiveReferenceGuardApi;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private TransactionStatus transactionStatus;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PortalConversationService service;

    /**
     * 创建门户会话服务和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(transactionManager.getTransaction(any()))
                .thenReturn(transactionStatus);
        service = new PortalConversationService(
                currentAdministratorApi,
                publicationService,
                channelAccessGateway,
                agentRunService,
                conversationMapper,
                messageMapper,
                speechMessageAttachmentService,
                archiveReferenceGuardApi,
                transactionManager,
                objectMapper);
    }

    /**
     * 验证会话仍被冷存储归档子记录引用时拒绝物理删除。
     */
    @Test
    void rejectsDeletingConversationReferencedByArchivedResources() {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(5L);
        when(conversationMapper.selectOwnedPortalConversationForUpdate(31L, 5L))
                .thenReturn(portalConversation());
        when(conversationMapper.hasRunningRun(31L)).thenReturn(false);
        when(archiveReferenceGuardApi.hasExternalReferences(
                "AGENT_CONVERSATION",
                "31")).thenReturn(true);

        assertThatThrownBy(() -> service.delete(31L))
                .isInstanceOfSatisfying(
                        HaozGptProblemException.class,
                        exception -> assertThat(exception.type())
                                .isEqualTo("conversation-archive-reference"));

        verify(conversationMapper, never()).deleteById(31L);
    }

    /**
     * 验证门户会话保存管理员主体和兼容渠道事实。
     */
    @Test
    void createsPortalConversationWithChannelAndAdministratorSubject() {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(5L);
        ResolvedChannel resolved = resolvedChannel();
        when(channelAccessGateway.resolvePortalChannel(3L)).thenReturn(resolved);
        doAnswer(invocation -> {
            AgentConversationEntity entity = invocation.getArgument(0);
            entity.setId(31L);
            return 1;
        }).when(conversationMapper).insert(any(AgentConversationEntity.class));

        var created = service.create(3L);

        assertThat(created.id()).isEqualTo(31L);
        assertThat(created.publicationVersion()).isEqualTo(2L);
        ArgumentCaptor<AgentConversationEntity> captor =
                ArgumentCaptor.forClass(AgentConversationEntity.class);
        verify(conversationMapper).insert(captor.capture());
        assertThat(captor.getValue()).satisfies(conversation -> {
            assertThat(conversation.getConversationScope()).isEqualTo("PORTAL");
            assertThat(conversation.getOwnerUserId()).isEqualTo(5L);
            assertThat(conversation.getChannelId()).isEqualTo(7L);
            assertThat(conversation.getSubjectType()).isEqualTo("ADMIN");
        });
    }

    /**
     * 验证门户运行沿用会话固定发布版本和渠道知识库范围。
     */
    @Test
    void startsPortalRunWithPinnedPublicationAndChannelFacts() {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(5L);
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        when(conversationMapper.selectOwnedPortalConversationForUpdate(31L, 5L))
                .thenReturn(new PortalConversationRow(
                        31L,
                        "薪资咨询",
                        3L,
                        "客服助手",
                        2L,
                        "session-31",
                        now,
                        now));
        when(conversationMapper.hasRunningRun(31L)).thenReturn(false);
        ResolvedChannel resolved = resolvedChannel();
        when(channelAccessGateway.resolvePortalChannel(3L, 2L))
                .thenReturn(resolved);
        SseEmitter emitter = new SseEmitter();
        when(agentRunService.startPublishedRun(
                        any(),
                        any(Long.class),
                        any(),
                        any(),
                        any(),
                        any(Long.class),
                        any(),
                        any()))
                .thenReturn(emitter);

        assertThat(service.startRun(31L, "固定发薪日是几号？", "request-31"))
                .isSameAs(emitter);

        verify(agentRunService).startPublishedRun(
                resolved.publication().snapshot(),
                2L,
                "固定发薪日是几号？",
                "session-31",
                "request-31",
                31L,
                Set.of(11L),
                new AgentRunService.RunAccessContext(7L, null));
    }

    /**
     * 验证 ASR 失败时不会启动运行或创建用户消息。
     */
    @Test
    void doesNotStartRunWhenSpeechRecognitionFails() {
        MockMultipartFile audio = new MockMultipartFile(
                "audio",
                "question.webm",
                "audio/webm",
                "voice".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(speechMessageAttachmentService.prepareAudioInput(audio))
                .thenThrow(new IllegalStateException("语音识别失败"));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.startVoiceRun(31L, audio, "request-voice"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("语音识别失败");

        verifyNoInteractions(conversationMapper);
        verifyNoInteractions(agentRunService);
    }

    /**
     * 验证 ASR 和原始音频保存完成后才进入会话加锁事务。
     */
    @Test
    void preparesVoiceAudioBeforeLockingConversation() {
        MockMultipartFile audio = voiceFile();
        PreparedAudioInput prepared = preparedAudio();
        when(speechMessageAttachmentService.prepareAudioInput(audio))
                .thenReturn(prepared);
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(5L);
        when(conversationMapper.selectOwnedPortalConversationForUpdate(31L, 5L))
                .thenReturn(portalConversation());
        when(conversationMapper.hasRunningRun(31L)).thenReturn(false);
        ResolvedChannel resolved = resolvedChannel();
        when(channelAccessGateway.resolvePortalChannel(3L, 2L))
                .thenReturn(resolved);
        SseEmitter emitter = new SseEmitter();
        when(agentRunService.startPublishedPortalRun(
                        any(),
                        any(Long.class),
                        any(),
                        any(),
                        any(),
                        any(Long.class),
                        any(),
                        any()))
                .thenReturn(new PortalRunStart(emitter, 81L));

        assertThat(service.startVoiceRun(31L, audio, "request-voice"))
                .isSameAs(emitter);

        var order = inOrder(
                speechMessageAttachmentService,
                conversationMapper);
        order.verify(speechMessageAttachmentService)
                .prepareAudioInput(audio);
        order.verify(conversationMapper)
                .selectOwnedPortalConversationForUpdate(31L, 5L);
        verify(speechMessageAttachmentService)
                .bindAudioInput(81L, prepared);
    }

    /**
     * 验证事务阶段失败时删除事务外已经保存的原始音频对象。
     */
    @Test
    void discardsPreparedAudioWhenTransactionalVoiceStartFails() {
        MockMultipartFile audio = voiceFile();
        PreparedAudioInput prepared = preparedAudio();
        when(speechMessageAttachmentService.prepareAudioInput(audio))
                .thenReturn(prepared);
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(5L);
        when(conversationMapper.selectOwnedPortalConversationForUpdate(31L, 5L))
                .thenReturn(portalConversation());
        when(conversationMapper.hasRunningRun(31L)).thenReturn(false);
        ResolvedChannel resolved = resolvedChannel();
        when(channelAccessGateway.resolvePortalChannel(3L, 2L))
                .thenReturn(resolved);
        when(agentRunService.startPublishedPortalRun(
                        any(),
                        any(Long.class),
                        any(),
                        any(),
                        any(),
                        any(Long.class),
                        any(),
                        any()))
                .thenThrow(new IllegalStateException("运行创建失败"));

        assertThatThrownBy(
                        () -> service.startVoiceRun(
                                31L,
                                audio,
                                "request-voice"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("运行创建失败");

        verify(speechMessageAttachmentService)
                .discardAudioInput(prepared);
    }

    /**
     * 创建固定语音上传。
     *
     * @return 语音上传
     */
    private MockMultipartFile voiceFile() {
        return new MockMultipartFile(
                "audio",
                "question.webm",
                "audio/webm",
                "voice".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * 创建已经识别并保存的语音输入。
     *
     * @return 待绑定语音
     */
    private PreparedAudioInput preparedAudio() {
        return new PreparedAudioInput(
                new StoredObject(
                        StorageType.MINIO,
                        "haozgpt",
                        "agent-audio/input/question.webm",
                        "audio/webm",
                        5L,
                        "etag"),
                7L,
                "如何退款？",
                1200L);
    }

    /**
     * 创建固定门户会话投影。
     *
     * @return 门户会话
     */
    private PortalConversationRow portalConversation() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new PortalConversationRow(
                31L,
                "薪资咨询",
                3L,
                "客服助手",
                2L,
                "session-31",
                now,
                now);
    }

    /**
     * 创建门户测试使用的渠道和发布快照。
     *
     * @return 已解析渠道
     */
    private ResolvedChannel resolvedChannel() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        ChannelRecord channel = new ChannelRecord(
                7L,
                "legacy-web-3",
                "客服助手 兼容 Web",
                "WEB",
                3L,
                "CURRENT",
                null,
                null,
                null,
                "ENABLED",
                "ANONYMOUS",
                null,
                null,
                null,
                null,
                "[]",
                "[]",
                1,
                "{}",
                null,
                "UNTESTED",
                null,
                null,
                Set.of(11L),
                now,
                now);
        AgentExecutionSnapshot snapshot = new AgentExecutionSnapshot(
                3L,
                "客服助手",
                null,
                7L,
                "回答问题",
                1L,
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
                Set.of(11L),
                Set.of());
        return new ResolvedChannel(
                channel,
                new PublishedExecution(2L, snapshot),
                Set.of(11L));
    }
}
