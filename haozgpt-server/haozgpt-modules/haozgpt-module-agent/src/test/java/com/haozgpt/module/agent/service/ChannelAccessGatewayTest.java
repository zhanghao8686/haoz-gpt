package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.ChannelRepository.ChannelMessageRecord;
import com.haozgpt.module.agent.repository.ChannelRepository.PublicConversationRecord;
import com.haozgpt.module.agent.repository.ChannelRepository;
import com.haozgpt.module.agent.repository.ChannelRepository.ChannelRecord;
import com.haozgpt.module.agent.service.ChannelAccessGateway.ChannelAccessRequest;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackCommand;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackView;
import com.haozgpt.module.agent.service.PublicationService.PublishedExecution;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.ArgumentCaptor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

class ChannelAccessGatewayTest {

    private static final String MASTER_KEY =
            "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    @Mock
    private ChannelRepository repository;

    @Mock
    private AgentDraftService agentDraftService;

    @Mock
    private PublicationService publicationService;

    @Mock
    private AgentRunService agentRunService;

    @Mock
    private FeedbackService feedbackService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ChannelAccessGateway gateway;

    /**
     * 创建渠道访问网关和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        gateway = new ChannelAccessGateway(
                repository,
                agentDraftService,
                publicationService,
                agentRunService,
                feedbackService,
                AesGcmCredentialCipher.fromBase64(MASTER_KEY),
                objectMapper);
    }

    /**
     * 验证渠道停用、白名单拒绝和限流均发生在创建运行之前。
     */
    @Test
    void rejectsUnavailableOrUntrustedRequestsBeforeRunCreation() {
        when(repository.findByKey("disabled"))
                .thenReturn(java.util.Optional.of(channel(
                        "disabled", "DISABLED", List.of(), List.of(), 1)));
        assertThatThrownBy(() -> gateway.startRun(
                        "disabled",
                        "问题",
                        "session",
                        "request-disabled",
                        request("127.0.0.1", "https://example.com")))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("channel-unavailable"));

        when(repository.findByKey("restricted"))
                .thenReturn(java.util.Optional.of(channel(
                        "restricted",
                        "ENABLED",
                        List.of("10.0.0.0/8"),
                        List.of("allowed.example.com"),
                        1)));
        assertThatThrownBy(() -> gateway.startRun(
                        "restricted",
                        "问题",
                        "session",
                        "request-ip",
                        request("203.0.113.8", "https://allowed.example.com")))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("channel-ip-rejected"));

        when(repository.findByKey("limited"))
                .thenReturn(java.util.Optional.of(channel(
                        "limited", "ENABLED", List.of(), List.of(), 1)));
        when(repository.consumeChannelQuota(
                        eq(7L), eq(1), eq(1000), eq("request-limit"), any()))
                .thenReturn(false);
        assertThatThrownBy(() -> gateway.startRun(
                        "limited",
                        "问题",
                        "session",
                        "request-limit",
                        request("127.0.0.1", "https://example.com")))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("channel-rate-limit-exceeded"));

        verify(agentRunService, never()).startPublishedRun(
                any(), anyLong(), any(), any(), any(), anyLong(), any(), any());
    }

    /**
     * 验证固定版本、渠道知识子集和渠道主键进入统一运行入口。
     */
    @Test
    void startsPinnedRunWithChannelFactsAndKnowledgeScope() {
        ChannelRecord channel = channel(
                "web-key",
                "ENABLED",
                List.of(),
                List.of("example.com"),
                60);
        when(repository.findByKey("web-key"))
                .thenReturn(java.util.Optional.of(channel));
        when(repository.consumeChannelQuota(
                        eq(7L), eq(60), eq(1000), eq("request-1"), any()))
                .thenReturn(true);
        AgentExecutionSnapshot snapshot = snapshot(Set.of(11L, 12L));
        when(publicationService.resolvePublishedRun(3L, 2L))
                .thenReturn(new PublishedExecution(2L, snapshot));
        when(repository.upsertConversation(
                        eq(channel),
                        eq(2L),
                        eq("session"),
                        any()))
                .thenReturn(44L);

        gateway.startRun(
                "web-key",
                "固定发薪日是几号？",
                "session",
                "request-1",
                request("127.0.0.1", "https://example.com"));

        verify(agentDraftService).requireEnabled(3L);
        verify(agentRunService).startPublishedRun(
                snapshot,
                2L,
                "固定发薪日是几号？",
                "session",
                "request-1",
                44L,
                Set.of(12L),
                new AgentRunService.RunAccessContext(7L, null));
    }

    /**
     * 验证 API Key 和签名回调策略要求对应认证上下文。
     */
    @Test
    void requiresConfiguredAccessPolicyEvidence() {
        when(repository.findByKey("api"))
                .thenReturn(java.util.Optional.of(channel(
                        "api", "ENABLED", List.of(), List.of(), 60, "API_KEY")));
        assertThatThrownBy(() -> gateway.getPublicConfiguration(
                        "api",
                        request("127.0.0.1", null)))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("channel-api-key-required"));

        when(repository.findByKey("callback"))
                .thenReturn(java.util.Optional.of(channel(
                        "callback",
                        "ENABLED",
                        List.of(),
                        List.of(),
                        60,
                        "SIGNED_CALLBACK")));
        assertThatThrownBy(() -> gateway.getPublicConfiguration(
                        "callback",
                        request("127.0.0.1", null)))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("channel-signature-required"));
    }

    /**
     * 验证轻身份渠道可先读取公开配置，但创建会话时仍要求身份。
     */
    @Test
    void exposesLightIdentityConfigurationBeforeConversationCreation() {
        ChannelRecord channel = channel(
                "identity",
                "ENABLED",
                List.of(),
                List.of(),
                60,
                "LIGHT_IDENTITY");
        when(repository.findByKey("identity")).thenReturn(Optional.of(channel));
        when(publicationService.resolvePublishedRun(3L, 2L))
                .thenReturn(new PublishedExecution(2L, snapshot(Set.of(12L))));

        assertThat(gateway.getPublicConfiguration(
                        "identity",
                        request("127.0.0.1", null))
                .accessPolicy())
                .isEqualTo("LIGHT_IDENTITY");

        assertThatThrownBy(() -> gateway.createConversation(
                        "identity",
                        null,
                        null,
                        request("127.0.0.1", null)))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("channel-light-identity-required"));
    }

    /**
     * 验证公开会话使用加密令牌恢复消息，并按会话固定版本继续运行。
     */
    @Test
    void createsRestoresAndRunsPublicConversationWithOpaqueSession() {
        ChannelRecord channel = channel(
                "web-key",
                "ENABLED",
                List.of(),
                List.of(),
                60);
        AgentExecutionSnapshot snapshot = snapshot(Set.of(11L, 12L));
        when(repository.findByKey("web-key"))
                .thenReturn(Optional.of(channel));
        when(publicationService.resolvePublishedRun(3L, 2L))
                .thenReturn(new PublishedExecution(2L, snapshot));
        when(repository.upsertConversation(
                        eq(channel),
                        eq(2L),
                        any(),
                        any()))
                .thenReturn(44L);

        var created = gateway.createConversation(
                "web-key",
                null,
                null,
                request("127.0.0.1", null));

        ArgumentCaptor<String> sessionCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).upsertConversation(
                eq(channel),
                eq(2L),
                sessionCaptor.capture(),
                any());
        assertThat(created.id()).isEqualTo(44L);
        assertThat(created.sessionToken()).startsWith("v1:");
        assertThat(created.sessionToken()).doesNotContain(sessionCaptor.getValue());

        PublicConversationRecord conversation = conversation(
                44L,
                channel,
                sessionCaptor.getValue());
        when(repository.findPublicConversation(
                        7L,
                        44L,
                        sessionCaptor.getValue()))
                .thenReturn(Optional.of(conversation));
        when(repository.findConversationMessages(44L))
                .thenReturn(List.of(new ChannelMessageRecord(
                        81L,
                        "ASSISTANT",
                        "固定发薪日为每月 10 日。",
                        OffsetDateTime.parse("2026-08-20T08:01:00Z"),
                        91L,
                        "[]",
                        "completed",
                        "request-old",
                        320L)));

        var restored = gateway.getConversation(
                "web-key",
                44L,
                created.sessionToken(),
                request("127.0.0.1", null));

        assertThat(restored.messages()).singleElement()
                .satisfies(message -> {
                    assertThat(message.id()).isEqualTo(81L);
                    assertThat(message.content()).contains("每月 10 日");
                    assertThat(message.status()).isEqualTo("completed");
                });

        when(repository.consumeChannelQuota(
                        eq(7L), eq(60), eq(1000), eq("request-new"), any()))
                .thenReturn(true);
        when(repository.hasRunningRun(44L)).thenReturn(false);
        SseEmitter emitter = new SseEmitter();
        when(agentRunService.startPublishedRun(
                        snapshot,
                        2L,
                        "下个月也一样吗？",
                        sessionCaptor.getValue(),
                        "request-new",
                        44L,
                        Set.of(12L),
                        new AgentRunService.RunAccessContext(7L, null)))
                .thenReturn(emitter);

        assertThat(gateway.startConversationRun(
                "web-key",
                44L,
                "下个月也一样吗？",
                created.sessionToken(),
                "request-new",
                request("127.0.0.1", null))).isSameAs(emitter);
    }

    /**
     * 验证嵌入会话令牌不能跨会话或跨父页面来源使用。
     */
    @Test
    void rejectsEmbedSessionTokenForDifferentConversationOrOrigin() {
        ChannelRecord channel = channel(
                "embed-key",
                "EMBED",
                "ENABLED",
                List.of(),
                List.of("allowed.example.com"),
                60);
        when(repository.findByKey("embed-key"))
                .thenReturn(Optional.of(channel));
        when(publicationService.resolvePublishedRun(3L, 2L))
                .thenReturn(new PublishedExecution(2L, snapshot(Set.of(12L))));
        when(repository.upsertConversation(
                        eq(channel),
                        eq(2L),
                        any(),
                        any()))
                .thenReturn(44L);

        var session = gateway.createEmbedSession(
                "embed-key",
                null,
                null,
                "1.0.0",
                request("127.0.0.1", "https://allowed.example.com"));

        assertThatThrownBy(() -> gateway.getConversation(
                        "embed-key",
                        45L,
                        session.conversation().sessionToken(),
                        request("127.0.0.1", "https://allowed.example.com")))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("public-session-invalid"));

        assertThatThrownBy(() -> gateway.getConversation(
                        "embed-key",
                        44L,
                        session.conversation().sessionToken(),
                        request("127.0.0.1", "https://evil.example.com")))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("public-session-origin-rejected"));
    }

    /**
     * 验证停止和重新生成只能操作当前公开会话自己的运行与消息。
     */
    @Test
    void stopsAndRegeneratesOwnedPublicRun() {
        ChannelRecord channel = channel(
                "web-key",
                "ENABLED",
                List.of(),
                List.of(),
                60);
        AgentExecutionSnapshot snapshot = snapshot(Set.of(12L));
        when(repository.findByKey("web-key")).thenReturn(Optional.of(channel));
        when(publicationService.resolvePublishedRun(3L, 2L))
                .thenReturn(new PublishedExecution(2L, snapshot));
        when(repository.upsertConversation(eq(channel), eq(2L), any(), any()))
                .thenReturn(44L);
        var created = gateway.createConversation(
                "web-key",
                null,
                null,
                request("127.0.0.1", null));
        ArgumentCaptor<String> sessionCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).upsertConversation(
                eq(channel),
                eq(2L),
                sessionCaptor.capture(),
                any());
        when(repository.findPublicConversation(7L, 44L, sessionCaptor.getValue()))
                .thenReturn(Optional.of(conversation(
                        44L,
                        channel,
                        sessionCaptor.getValue())));
        when(repository.isRunOwnedByConversation(44L, 91L)).thenReturn(true);
        when(agentRunService.requestCancellation(91L)).thenReturn(true);

        var stopped = gateway.stopConversationRun(
                "web-key",
                44L,
                91L,
                created.sessionToken(),
                request("127.0.0.1", null));

        assertThat(stopped.runId()).isEqualTo(91L);
        assertThat(stopped.status()).isEqualTo("CANCELLING");

        when(repository.hasRunningRun(44L)).thenReturn(false);
        when(repository.findUserMessageBeforeAssistant(44L, 81L))
                .thenReturn(Optional.of("原问题"));
        when(repository.consumeChannelQuota(
                        eq(7L), eq(60), eq(1000), eq("request-regenerate"), any()))
                .thenReturn(true);
        SseEmitter emitter = new SseEmitter();
        when(agentRunService.startPublishedRun(
                        snapshot,
                        2L,
                        "原问题",
                        sessionCaptor.getValue(),
                        "request-regenerate",
                        44L,
                        Set.of(12L),
                        new AgentRunService.RunAccessContext(7L, null)))
                .thenReturn(emitter);

        assertThat(gateway.regenerateConversationMessage(
                "web-key",
                44L,
                81L,
                created.sessionToken(),
                "request-regenerate",
                request("127.0.0.1", null))).isSameAs(emitter);
    }

    /**
     * 验证公开反馈从会话令牌和数据库会话读取主体归属。
     */
    @Test
    void submitsFeedbackForOwnedPublicMessage() {
        ChannelRecord channel = channel(
                "web-key",
                "ENABLED",
                List.of(),
                List.of(),
                60);
        AgentExecutionSnapshot snapshot = snapshot(Set.of(12L));
        when(repository.findByKey("web-key")).thenReturn(Optional.of(channel));
        when(repository.findById(7L)).thenReturn(Optional.of(channel));
        when(publicationService.resolvePublishedRun(3L, 2L))
                .thenReturn(new PublishedExecution(2L, snapshot));
        when(repository.upsertConversation(eq(channel), eq(2L), any(), any()))
                .thenReturn(44L);
        var created = gateway.createConversation(
                "web-key",
                null,
                null,
                request("127.0.0.1", null));
        ArgumentCaptor<String> sessionCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).upsertConversation(
                eq(channel),
                eq(2L),
                sessionCaptor.capture(),
                any());
        PublicConversationRecord conversation = conversation(
                44L,
                channel,
                sessionCaptor.getValue());
        when(repository.findPublicConversation(7L, 44L, sessionCaptor.getValue()))
                .thenReturn(Optional.of(conversation));
        FeedbackCommand command =
                new FeedbackCommand("DISLIKE", "INACCURATE", "答案不准确");
        when(feedbackService.submitPublic(
                        81L,
                        44L,
                        7L,
                        "a".repeat(64),
                        command))
                .thenReturn(feedback());

        assertThat(gateway.submitMessageFeedback(
                81L,
                created.sessionToken(),
                command,
                request("127.0.0.1", null))).isEqualTo(feedback());

        verify(feedbackService).submitPublic(
                81L,
                44L,
                7L,
                "a".repeat(64),
                command);
    }

    /**
     * 创建访问请求。
     *
     * @param clientIp 客户端 IP
     * @param origin 来源
     * @return 访问请求
     */
    private ChannelAccessRequest request(String clientIp, String origin) {
        return new ChannelAccessRequest(
                clientIp,
                origin,
                null,
                null,
                null,
                false,
                null);
    }

    /**
     * 创建渠道记录。
     *
     * @param channelKey 渠道标识
     * @param status 渠道状态
     * @param ipAllowlist IP 白名单
     * @param domainAllowlist 域名白名单
     * @param rateLimit 每分钟限流
     * @return 渠道记录
     */
    private ChannelRecord channel(
            String channelKey,
            String status,
            List<String> ipAllowlist,
            List<String> domainAllowlist,
            Integer rateLimit) {
        return channel(
                channelKey,
                status,
                ipAllowlist,
                domainAllowlist,
                rateLimit,
                "ANONYMOUS");
    }

    /**
     * 创建指定类型的渠道记录。
     *
     * @param channelKey 渠道标识
     * @param channelType 渠道类型
     * @param status 渠道状态
     * @param ipAllowlist IP 白名单
     * @param domainAllowlist 域名白名单
     * @param rateLimit 每分钟限流
     * @return 渠道记录
     */
    private ChannelRecord channel(
            String channelKey,
            String channelType,
            String status,
            List<String> ipAllowlist,
            List<String> domainAllowlist,
            Integer rateLimit) {
        return channel(
                channelKey,
                channelType,
                status,
                ipAllowlist,
                domainAllowlist,
                rateLimit,
                "ANONYMOUS");
    }

    /**
     * 创建指定访问策略的渠道记录。
     *
     * @param channelKey 渠道标识
     * @param status 渠道状态
     * @param ipAllowlist IP 白名单
     * @param domainAllowlist 域名白名单
     * @param rateLimit 每分钟限流
     * @param accessPolicy 访问策略
     * @return 渠道记录
     */
    private ChannelRecord channel(
            String channelKey,
            String status,
            List<String> ipAllowlist,
            List<String> domainAllowlist,
            Integer rateLimit,
            String accessPolicy) {
        return channel(
                channelKey,
                "WEB",
                status,
                ipAllowlist,
                domainAllowlist,
                rateLimit,
                accessPolicy);
    }

    /**
     * 创建指定类型和访问策略的渠道记录。
     *
     * @param channelKey 渠道标识
     * @param channelType 渠道类型
     * @param status 渠道状态
     * @param ipAllowlist IP 白名单
     * @param domainAllowlist 域名白名单
     * @param rateLimit 每分钟限流
     * @param accessPolicy 访问策略
     * @return 渠道记录
     */
    private ChannelRecord channel(
            String channelKey,
            String channelType,
            String status,
            List<String> ipAllowlist,
            List<String> domainAllowlist,
            Integer rateLimit,
            String accessPolicy) {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new ChannelRecord(
                7L,
                channelKey,
                "官网咨询",
                channelType,
                3L,
                "PINNED",
                19L,
                2L,
                "SUPERSEDED",
                status,
                accessPolicy,
                "你好",
                "暂时无法回答",
                rateLimit,
                1000,
                objectMapper.valueToTree(ipAllowlist).toString(),
                objectMapper.valueToTree(domainAllowlist).toString(),
                1,
                "{}",
                null,
                "SUCCEEDED",
                now,
                null,
                Set.of(12L),
                now,
                now);
    }

    /**
     * 创建公开会话查询记录。
     *
     * @param conversationId 会话主键
     * @param channel 渠道记录
     * @param sessionId 会话标识
     * @return 公开会话记录
     */
    private PublicConversationRecord conversation(
            long conversationId,
            ChannelRecord channel,
            String sessionId) {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new PublicConversationRecord(
                conversationId,
                channel.id(),
                channel.agentId(),
                "客服助手",
                2L,
                sessionId,
                "a".repeat(64),
                "新对话",
                now,
                now);
    }

    /**
     * 创建公开反馈测试记录。
     *
     * @return 反馈记录
     */
    private FeedbackView feedback() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new FeedbackView(
                21L,
                81L,
                "DISLIKE",
                "INACCURATE",
                "答案不准确",
                now,
                now);
    }

    /**
     * 创建发布快照。
     *
     * @param knowledgeBaseIds 授权知识库
     * @return 发布快照
     */
    private AgentExecutionSnapshot snapshot(Set<Long> knowledgeBaseIds) {
        return new AgentExecutionSnapshot(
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
                knowledgeBaseIds,
                Set.of());
    }
}
