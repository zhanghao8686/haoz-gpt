package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.ChannelRepository;
import com.haozgpt.module.agent.repository.ChannelRepository.ChannelMessageRecord;
import com.haozgpt.module.agent.repository.ChannelRepository.ChannelRecord;
import com.haozgpt.module.agent.repository.ChannelRepository.ConversationSubject;
import com.haozgpt.module.agent.repository.ChannelRepository.PublicConversationRecord;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackCommand;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackView;
import com.haozgpt.module.agent.service.PublicationService.PublicationView;
import com.haozgpt.module.agent.service.PublicationService.PublishedExecution;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.web.error.HaozGptProblemException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class ChannelAccessGateway {

    private static final Duration PUBLIC_SESSION_DURATION = Duration.ofDays(30);
    private static final Duration EMBED_SESSION_DURATION = Duration.ofMinutes(30);

    private final ChannelRepository repository;
    private final AgentDraftService agentDraftService;
    private final PublicationService publicationService;
    private final AgentRunService agentRunService;
    private final FeedbackService feedbackService;
    private final AesGcmCredentialCipher credentialCipher;
    private final ObjectMapper objectMapper;

    /**
     * 创建统一渠道访问网关。
     *
     * @param repository 渠道仓储
     * @param agentDraftService Agent 草稿服务
     * @param publicationService 发布服务
     * @param agentRunService Agent 运行服务
     * @param feedbackService 反馈服务
     * @param credentialCipher 会话令牌加密器
     * @param objectMapper JSON 编解码器
     */
    public ChannelAccessGateway(
            ChannelRepository repository,
            AgentDraftService agentDraftService,
            PublicationService publicationService,
            AgentRunService agentRunService,
            FeedbackService feedbackService,
            AesGcmCredentialCipher credentialCipher,
            ObjectMapper objectMapper) {
        this.repository = repository;
        this.agentDraftService = agentDraftService;
        this.publicationService = publicationService;
        this.agentRunService = agentRunService;
        this.feedbackService = feedbackService;
        this.credentialCipher = credentialCipher;
        this.objectMapper = objectMapper;
    }

    /**
     * 查询经过访问策略校验的公开渠道配置。
     *
     * @param channelKey 渠道标识
     * @param request 访问上下文
     * @return 公开配置
     */
    public PublicChannelView getPublicConfiguration(
            String channelKey,
            ChannelAccessRequest request) {
        ChannelRecord channel = requireChannel(channelKey);
        if ("LIGHT_IDENTITY".equals(channel.accessPolicy())) {
            requireEnabledChannel(channel);
            validateIpAllowlist(channel, request.clientIp());
            validateDomainAllowlist(channel, request.origin());
            return toPublicChannelView(resolveAvailableChannel(channel));
        }
        ResolvedChannel resolved = authorize(channelKey, request, false, null);
        return toPublicChannelView(resolved);
    }

    /**
     * 创建公开页面使用的持久化会话和加密会话令牌。
     *
     * @param channelKey 渠道标识
     * @param subjectKey 轻量身份稳定标识
     * @param subjectDisplayName 轻量身份展示名
     * @param request 访问上下文
     * @return 公开会话
     */
    @Transactional
    public PublicConversationView createConversation(
            String channelKey,
            String subjectKey,
            String subjectDisplayName,
            ChannelAccessRequest request) {
        ResolvedChannel resolved = authorize(
                channelKey,
                withSubject(request, subjectKey, subjectDisplayName),
                false,
                null);
        requirePublicPageChannel(resolved.channel(), false);
        return createConversation(
                resolved,
                withSubject(request, subjectKey, subjectDisplayName),
                PUBLIC_SESSION_DURATION);
    }

    /**
     * 为嵌入组件创建短期会话，不向前端下发渠道密钥。
     *
     * @param channelKey 渠道标识
     * @param subjectKey 轻量身份稳定标识
     * @param subjectDisplayName 轻量身份展示名
     * @param componentVersion 组件版本
     * @param request 访问上下文
     * @return 嵌入会话
     */
    @Transactional
    public EmbedSessionView createEmbedSession(
            String channelKey,
            String subjectKey,
            String subjectDisplayName,
            String componentVersion,
            ChannelAccessRequest request) {
        ChannelAccessRequest identified =
                withSubject(request, subjectKey, subjectDisplayName);
        ResolvedChannel resolved = authorize(
                channelKey,
                identified,
                false,
                null);
        requirePublicPageChannel(resolved.channel(), true);
        String normalizedVersion = componentVersion == null
                ? null
                : componentVersion.trim();
        if (normalizedVersion != null && normalizedVersion.length() > 64) {
            throw new HaozGptProblemException(
                    HttpStatus.BAD_REQUEST,
                    "validation-failed",
                    "嵌入组件参数校验失败",
                    "组件版本不能超过 64 个字符");
        }
        PublicConversationView conversation = createConversation(
                resolved,
                identified,
                EMBED_SESSION_DURATION);
        return new EmbedSessionView(
                toPublicChannelView(resolved),
                conversation,
                normalizedVersion);
    }

    /**
     * 使用加密会话令牌恢复公开会话和消息。
     *
     * @param channelKey 渠道标识
     * @param conversationId 会话主键
     * @param sessionToken 加密会话令牌
     * @param request 访问上下文
     * @return 公开会话详情
     */
    public PublicConversationView getConversation(
            String channelKey,
            long conversationId,
            String sessionToken,
            ChannelAccessRequest request) {
        PublicSessionContext context = requirePublicSession(
                channelKey,
                conversationId,
                sessionToken,
                request);
        return toConversationView(
                context,
                sessionToken,
                repository.findConversationMessages(conversationId));
    }

    /**
     * 使用已校验的公开会话启动一次流式运行。
     *
     * @param channelKey 渠道标识
     * @param conversationId 会话主键
     * @param message 用户消息
     * @param sessionToken 加密会话令牌
     * @param requestId 请求标识
     * @param request 访问上下文
     * @return SSE 事件流
     */
    @Transactional
    public SseEmitter startConversationRun(
            String channelKey,
            long conversationId,
            String message,
            String sessionToken,
            String requestId,
            ChannelAccessRequest request) {
        PublicSessionContext context = requirePublicSession(
                channelKey,
                conversationId,
                sessionToken,
                request);
        rejectRunningConversation(conversationId);
        consumeQuota(context.channel(), requestId);
        return startConversationRun(context, message, requestId);
    }

    /**
     * 请求停止当前公开会话的一次运行。
     *
     * @param channelKey 渠道标识
     * @param conversationId 会话主键
     * @param runId 运行主键
     * @param sessionToken 加密会话令牌
     * @param request 访问上下文
     * @return 取消请求结果
     */
    public CancellationView stopConversationRun(
            String channelKey,
            long conversationId,
            long runId,
            String sessionToken,
            ChannelAccessRequest request) {
        requirePublicSession(
                channelKey,
                conversationId,
                sessionToken,
                request);
        if (!repository.isRunOwnedByConversation(conversationId, runId)) {
            throw publicResourceNotFound("公开运行不存在或不属于当前会话");
        }
        if (!agentRunService.requestCancellation(runId)) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "public-run-not-running",
                    "回答已经结束",
                    "当前回答已经结束，不能再次停止");
        }
        return new CancellationView(runId, "CANCELLING");
    }

    /**
     * 重新执行指定助手消息之前的用户问题。
     *
     * @param channelKey 渠道标识
     * @param conversationId 会话主键
     * @param assistantMessageId 助手消息主键
     * @param sessionToken 加密会话令牌
     * @param requestId 请求标识
     * @param request 访问上下文
     * @return SSE 事件流
     */
    @Transactional
    public SseEmitter regenerateConversationMessage(
            String channelKey,
            long conversationId,
            long assistantMessageId,
            String sessionToken,
            String requestId,
            ChannelAccessRequest request) {
        PublicSessionContext context = requirePublicSession(
                channelKey,
                conversationId,
                sessionToken,
                request);
        rejectRunningConversation(conversationId);
        String message = repository.findUserMessageBeforeAssistant(
                        conversationId,
                        assistantMessageId)
                .orElseThrow(() -> publicResourceNotFound(
                        "助手消息不存在或不属于当前会话"));
        consumeQuota(context.channel(), requestId);
        return startConversationRun(context, message, requestId);
    }

    /**
     * 使用统一渠道入口创建会话并启动发布运行。
     *
     * @param channelKey 渠道标识
     * @param message 用户消息
     * @param sessionId 会话标识
     * @param requestId 请求标识
     * @param request 访问上下文
     * @return SSE 事件流
     */
    @Transactional
    public SseEmitter startRun(
            String channelKey,
            String message,
            String sessionId,
            String requestId,
            ChannelAccessRequest request) {
        ResolvedChannel resolved = authorize(
                channelKey, request, true, requestId);
        String resolvedSessionId = sessionId == null || sessionId.isBlank()
                ? UUID.randomUUID().toString()
                : sessionId.trim();
        ConversationSubject subject = subject(
                resolved.channel(), request, resolvedSessionId);
        long conversationId = repository.upsertConversation(
                resolved.channel(),
                resolved.publication().versionNo(),
                resolvedSessionId,
                subject);
        return agentRunService.startPublishedRun(
                resolved.publication().snapshot(),
                resolved.publication().versionNo(),
                message,
                resolvedSessionId,
                requestId,
                conversationId,
                resolved.knowledgeBaseScope(),
                new AgentRunService.RunAccessContext(
                        resolved.channel().id(),
                        request.apiKeyId()));
    }

    /**
     * 使用已通过协议验签的官方回调创建稳定会话和后台运行。
     *
     * @param channelKey 渠道标识
     * @param message 用户消息
     * @param externalSubjectId 外部主体标识
     * @param subjectDisplayName 主体展示名
     * @param externalConversationId 外部会话标识
     * @param requestId 请求标识
     * @param clientIp 回调来源 IP
     * @return 会话和运行主键
     */
    @Transactional
    public OfficialCallbackRun startOfficialCallbackRun(
            String channelKey,
            String message,
            String externalSubjectId,
            String subjectDisplayName,
            String externalConversationId,
            String requestId,
            String clientIp) {
        ChannelAccessRequest request = new ChannelAccessRequest(
                clientIp,
                null,
                null,
                externalSubjectId,
                subjectDisplayName,
                true,
                externalConversationId);
        ResolvedChannel resolved = authorize(
                channelKey,
                request,
                false,
                null);
        String conversationKey = blank(externalConversationId)
                ? externalSubjectId
                : externalConversationId;
        String sessionId = "callback-" + digest(
                resolved.channel().id() + ":" + conversationKey);
        long conversationId = repository.upsertConversation(
                resolved.channel(),
                resolved.publication().versionNo(),
                sessionId,
                subject(resolved.channel(), request, sessionId));
        long runId = agentRunService.startPublishedDetachedRun(
                resolved.publication().snapshot(),
                resolved.publication().versionNo(),
                message,
                sessionId,
                requestId,
                conversationId,
                resolved.knowledgeBaseScope(),
                new AgentRunService.RunAccessContext(
                        resolved.channel().id(),
                        null));
        return new OfficialCallbackRun(conversationId, runId);
    }

    /**
     * 通过旧 Agent ID 查询兼容 Web 渠道的发布信息。
     *
     * @param agentId Agent 主键
     * @param request 访问上下文
     * @return 当前发布信息
     */
    public PublicationView getLegacyPublication(
            long agentId,
            ChannelAccessRequest request) {
        authorize(legacyChannelKey(agentId), request, false, null);
        return publicationService.getCurrentPublication(agentId);
    }

    /**
     * 通过旧 Agent ID 运行兼容 Web 渠道。
     *
     * @param agentId Agent 主键
     * @param message 用户消息
     * @param sessionId 会话标识
     * @param requestId 请求标识
     * @param request 访问上下文
     * @return SSE 事件流
     */
    public SseEmitter startLegacyRun(
            long agentId,
            String message,
            String sessionId,
            String requestId,
            ChannelAccessRequest request) {
        return startRun(
                legacyChannelKey(agentId),
                message,
                sessionId,
                requestId,
                request);
    }

    /**
     * 创建公开会话、短期或长期令牌和初始安全视图。
     *
     * @param resolved 已解析渠道
     * @param request 访问上下文
     * @param sessionDuration 会话令牌有效期
     * @return 公开会话
     */
    private PublicConversationView createConversation(
            ResolvedChannel resolved,
            ChannelAccessRequest request,
            Duration sessionDuration) {
        String sessionId = UUID.randomUUID().toString();
        ConversationSubject subject = subject(
                resolved.channel(),
                request,
                sessionId);
        long conversationId = repository.upsertConversation(
                resolved.channel(),
                resolved.publication().versionNo(),
                sessionId,
                subject);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime expiresAt = now.plus(sessionDuration);
        String sessionToken = issueSessionToken(
                resolved.channel().id(),
                conversationId,
                sessionId,
                normalizedOrigin(request.origin()),
                expiresAt);
        PublicConversationRecord conversation = new PublicConversationRecord(
                conversationId,
                resolved.channel().id(),
                resolved.channel().agentId(),
                resolved.publication().snapshot().agentName(),
                resolved.publication().versionNo(),
                sessionId,
                subject.subjectKeyHash(),
                "新对话",
                now,
                now);
        return toConversationView(
                new PublicSessionContext(
                        resolved.channel(),
                        resolved.publication(),
                        resolved.knowledgeBaseScope(),
                        conversation,
                        expiresAt),
                sessionToken,
                List.of());
    }

    /**
     * 校验公开会话令牌、渠道归属、来源和固定发布版本。
     *
     * @param channelKey 渠道标识
     * @param conversationId 会话主键
     * @param sessionToken 加密会话令牌
     * @param request 访问上下文
     * @return 已校验公开会话
     */
    private PublicSessionContext requirePublicSession(
            String channelKey,
            long conversationId,
            String sessionToken,
            ChannelAccessRequest request) {
        ChannelRecord channel = requireChannel(channelKey);
        requireEnabledChannel(channel);
        validateIpAllowlist(channel, request.clientIp());
        PublicSessionCredential credential = readSessionToken(sessionToken);
        if (credential.channelId() != channel.id()
                || credential.conversationId() != conversationId) {
            throw publicSessionInvalid();
        }
        OffsetDateTime expiresAt = OffsetDateTime.ofInstant(
                java.time.Instant.ofEpochSecond(credential.expiresAtEpochSecond()),
                ZoneOffset.UTC);
        if (!expiresAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC))) {
            throw new HaozGptProblemException(
                    HttpStatus.UNAUTHORIZED,
                    "public-session-expired",
                    "公开会话已过期",
                    "公开会话凭证已过期，请重新进入咨询页面");
        }
        String tokenOrigin = credential.origin();
        if (tokenOrigin != null
                && !tokenOrigin.equals(normalizedOrigin(request.origin()))) {
            throw forbidden(
                    "public-session-origin-rejected",
                    "嵌入会话来源与初始化来源不一致");
        }
        PublicConversationRecord conversation = repository
                .findPublicConversation(
                        channel.id(),
                        conversationId,
                        credential.sessionId())
                .orElseThrow(this::publicSessionInvalid);
        if (conversation.agentId() != channel.agentId()) {
            throw publicSessionInvalid();
        }
        ResolvedChannel resolved = resolveAvailableChannel(
                channel,
                conversation.publicationVersion());
        return new PublicSessionContext(
                channel,
                resolved.publication(),
                resolved.knowledgeBaseScope(),
                conversation,
                expiresAt);
    }

    /**
     * 使用公开会话令牌提交当前主体的消息反馈。
     *
     * @param messageId 助手消息主键
     * @param sessionToken 公开会话令牌
     * @param command 反馈内容
     * @param request 访问上下文
     * @return 当前反馈
     */
    public FeedbackView submitMessageFeedback(
            long messageId,
            String sessionToken,
            FeedbackCommand command,
            ChannelAccessRequest request) {
        PublicSessionCredential credential = readSessionToken(sessionToken);
        ChannelRecord channel = repository.findById(credential.channelId())
                .orElseThrow(this::publicSessionInvalid);
        PublicSessionContext context = requirePublicSession(
                channel.channelKey(),
                credential.conversationId(),
                sessionToken,
                request);
        return feedbackService.submitPublic(
                messageId,
                context.conversation().id(),
                context.channel().id(),
                context.conversation().subjectKeyHash(),
                command);
    }

    /**
     * 使用已校验会话启动发布运行。
     *
     * @param context 公开会话上下文
     * @param message 用户消息
     * @param requestId 请求标识
     * @return SSE 事件流
     */
    private SseEmitter startConversationRun(
            PublicSessionContext context,
            String message,
            String requestId) {
        return agentRunService.startPublishedRun(
                context.publication().snapshot(),
                context.publication().versionNo(),
                message,
                context.conversation().sessionId(),
                requestId,
                context.conversation().id(),
                context.knowledgeBaseScope(),
                new AgentRunService.RunAccessContext(
                        context.channel().id(),
                        null));
    }

    /**
     * 将渠道和发布快照转换为安全公开配置。
     *
     * @param resolved 已解析渠道
     * @return 公开配置
     */
    private PublicChannelView toPublicChannelView(
            ResolvedChannel resolved) {
        ChannelRecord channel = resolved.channel();
        AgentExecutionSnapshot snapshot = resolved.publication().snapshot();
        return new PublicChannelView(
                channel.channelKey(),
                channel.name(),
                channel.channelType(),
                snapshot.agentId(),
                snapshot.agentName(),
                snapshot.description(),
                channel.welcomeMessage() == null
                        ? snapshot.conversationExperience().openingMessage()
                        : channel.welcomeMessage(),
                snapshot.conversationExperience().suggestedQuestions(),
                channel.accessPolicy());
    }

    /**
     * 将公开会话和消息转换为前端恢复视图。
     *
     * @param context 已校验会话
     * @param sessionToken 会话令牌
     * @param messages 消息记录
     * @return 会话视图
     */
    private PublicConversationView toConversationView(
            PublicSessionContext context,
            String sessionToken,
            List<ChannelMessageRecord> messages) {
        AgentExecutionSnapshot snapshot = context.publication().snapshot();
        return new PublicConversationView(
                context.conversation().id(),
                context.channel().channelKey(),
                context.conversation().agentId(),
                context.conversation().agentName(),
                context.conversation().publicationVersion(),
                context.conversation().title(),
                sessionToken,
                context.expiresAt(),
                context.channel().welcomeMessage() == null
                        ? snapshot.conversationExperience().openingMessage()
                        : context.channel().welcomeMessage(),
                snapshot.conversationExperience().suggestedQuestions(),
                messages.stream().map(this::toMessageView).toList(),
                context.conversation().createdAt(),
                context.conversation().updatedAt());
    }

    /**
     * 将消息记录转换为公开消息。
     *
     * @param message 消息记录
     * @return 公开消息
     */
    private PublicMessageView toMessageView(ChannelMessageRecord message) {
        return new PublicMessageView(
                message.id(),
                message.role(),
                message.content(),
                message.createdAt(),
                message.runId(),
                readCitations(message.citationsJson()),
                message.status(),
                message.requestId(),
                message.durationMs());
    }

    /**
     * 解析持久化引用数组。
     *
     * @param citationsJson 引用 JSON
     * @return 引用数组
     */
    private JsonNode readCitations(String citationsJson) {
        if (blank(citationsJson)) {
            return objectMapper.createArrayNode();
        }
        try {
            JsonNode citations = objectMapper.readTree(citationsJson);
            return citations.isArray()
                    ? citations
                    : objectMapper.createArrayNode();
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的消息引用无效", exception);
        }
    }

    /**
     * 拒绝公开会话并发创建第二个运行。
     *
     * @param conversationId 会话主键
     */
    private void rejectRunningConversation(long conversationId) {
        if (!repository.hasRunningRun(conversationId)) {
            return;
        }
        throw new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "conversation-run-active",
                "会话正在运行",
                "请先停止或等待当前回答结束");
    }

    /**
     * 占用一次渠道额度。
     *
     * @param channel 渠道记录
     * @param requestId 请求标识
     */
    private void consumeQuota(
            ChannelRecord channel,
            String requestId) {
        if (!repository.consumeChannelQuota(
                channel.id(),
                channel.rateLimitPerMinute(),
                channel.dailyQuota(),
                requestId,
                OffsetDateTime.now(ZoneOffset.UTC))) {
            throw new HaozGptProblemException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "channel-rate-limit-exceeded",
                    "渠道请求过于频繁",
                    "渠道分钟限流或每日额度已经用尽");
        }
    }

    /**
     * 限制公开咨询接口只服务 Web、H5 和 Embed 渠道。
     *
     * @param channel 渠道记录
     * @param embedRequired 是否必须为 Embed 渠道
     */
    private void requirePublicPageChannel(
            ChannelRecord channel,
            boolean embedRequired) {
        if (embedRequired && !"EMBED".equals(channel.channelType())) {
            throw unavailable(
                    "channel-type-invalid",
                    "该渠道不是嵌入组件渠道");
        }
        if (!embedRequired
                && !Set.of("WEB", "H5").contains(channel.channelType())) {
            throw unavailable(
                    "channel-type-invalid",
                    "该渠道不能用于公开咨询页面");
        }
    }

    /**
     * 将轻量身份写入访问上下文。
     *
     * @param request 原访问上下文
     * @param subjectKey 轻量身份稳定标识
     * @param subjectDisplayName 轻量身份展示名
     * @return 带轻量身份的访问上下文
     */
    private ChannelAccessRequest withSubject(
            ChannelAccessRequest request,
            String subjectKey,
            String subjectDisplayName) {
        return new ChannelAccessRequest(
                request.clientIp(),
                request.origin(),
                request.apiKeyId(),
                subjectKey,
                subjectDisplayName,
                request.signedCallbackVerified(),
                request.externalConversationId());
    }

    /**
     * 创建包含渠道、会话、来源和过期时间的加密令牌。
     *
     * @param channelId 渠道主键
     * @param conversationId 会话主键
     * @param sessionId 会话标识
     * @param origin 绑定来源
     * @param expiresAt 过期时间
     * @return 加密会话令牌
     */
    private String issueSessionToken(
            long channelId,
            long conversationId,
            String sessionId,
            String origin,
            OffsetDateTime expiresAt) {
        var payload = objectMapper.createObjectNode()
                .put("channelId", channelId)
                .put("conversationId", conversationId)
                .put("sessionId", sessionId)
                .put("expiresAt", expiresAt.toEpochSecond());
        if (origin != null) {
            payload.put("origin", origin);
        }
        try {
            return credentialCipher.encrypt(
                    objectMapper.writeValueAsString(payload));
        } catch (JacksonException exception) {
            throw new IllegalStateException("公开会话令牌生成失败", exception);
        }
    }

    /**
     * 解密并读取公开会话令牌。
     *
     * @param sessionToken 加密令牌
     * @return 会话凭证
     */
    private PublicSessionCredential readSessionToken(
            String sessionToken) {
        if (blank(sessionToken)) {
            throw publicSessionInvalid();
        }
        String payload;
        try {
            payload = credentialCipher.decrypt(sessionToken);
        } catch (RuntimeException exception) {
            throw publicSessionInvalid();
        }
        try {
            JsonNode node = objectMapper.readTree(payload);
            if (!node.isObject()
                    || !node.path("channelId").canConvertToLong()
                    || !node.path("conversationId").canConvertToLong()
                    || node.path("sessionId").asString("").isBlank()
                    || !node.path("expiresAt").canConvertToLong()) {
                throw publicSessionInvalid();
            }
            return new PublicSessionCredential(
                    node.path("channelId").asLong(),
                    node.path("conversationId").asLong(),
                    node.path("sessionId").asString(),
                    node.hasNonNull("origin")
                            ? node.path("origin").asString()
                            : null,
                    node.path("expiresAt").asLong());
        } catch (JacksonException exception) {
            throw publicSessionInvalid();
        }
    }

    /**
     * 规范化浏览器来源。
     *
     * @param origin 原始 Origin
     * @return 规范化来源或空值
     */
    private String normalizedOrigin(String origin) {
        if (blank(origin)) {
            return null;
        }
        try {
            URI uri = new URI(origin.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if (!Set.of("http", "https").contains(scheme)) {
                return null;
            }
            int port = uri.getPort();
            return scheme
                    + "://"
                    + uri.getHost().toLowerCase(Locale.ROOT)
                    + (port < 0 ? "" : ":" + port);
        } catch (URISyntaxException exception) {
            return null;
        }
    }

    /**
     * 创建公开会话凭证无效异常。
     *
     * @return 业务异常
     */
    private HaozGptProblemException publicSessionInvalid() {
        return new HaozGptProblemException(
                HttpStatus.UNAUTHORIZED,
                "public-session-invalid",
                "公开会话凭证无效",
                "公开会话凭证无效，请重新进入咨询页面");
    }

    /**
     * 创建公开会话资源不存在异常。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException publicResourceNotFound(
            String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "public-resource-not-found",
                "公开会话资源不存在",
                detail);
    }

    /**
     * 为门户解析兼容渠道，不执行外部来源和限流校验。
     *
     * @param agentId Agent 主键
     * @return 已解析渠道
     */
    public ResolvedChannel resolvePortalChannel(long agentId) {
        ChannelRecord channel = requireChannel(legacyChannelKey(agentId));
        requireEnabledChannel(channel);
        return resolveAvailableChannel(channel);
    }

    /**
     * 为门户历史会话解析兼容渠道和固定发布版本。
     *
     * @param agentId Agent 主键
     * @param publicationVersion 会话固定的发布版本
     * @return 已解析渠道
     */
    public ResolvedChannel resolvePortalChannel(
            long agentId,
            long publicationVersion) {
        ChannelRecord channel = requireChannel(legacyChannelKey(agentId));
        requireEnabledChannel(channel);
        return resolveAvailableChannel(channel, publicationVersion);
    }

    /**
     * 校验渠道、访问策略和可选额度。
     *
     * @param channelKey 渠道标识
     * @param request 访问上下文
     * @param consumeQuota 是否占用额度
     * @param requestId 请求标识
     * @return 已解析渠道
     */
    private ResolvedChannel authorize(
            String channelKey,
            ChannelAccessRequest request,
            boolean consumeQuota,
        String requestId) {
        ChannelRecord channel = requireChannel(channelKey);
        requireEnabledChannel(channel);
        validateAccessPolicy(channel, request);
        validateIpAllowlist(channel, request.clientIp());
        validateDomainAllowlist(channel, request.origin());
        if (consumeQuota && !repository.consumeChannelQuota(
                channel.id(),
                channel.rateLimitPerMinute(),
                channel.dailyQuota(),
                requestId,
                OffsetDateTime.now(ZoneOffset.UTC))) {
            throw new HaozGptProblemException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "channel-rate-limit-exceeded",
                    "渠道请求过于频繁",
                    "渠道分钟限流或每日额度已经用尽");
        }
        return resolveAvailableChannel(channel);
    }

    /**
     * 校验 Agent、发布版本和渠道知识库范围。
     *
     * @param channel 渠道记录
     * @return 已解析渠道
     */
    private ResolvedChannel resolveAvailableChannel(ChannelRecord channel) {
        PublishedExecution publication = resolvePublication(channel);
        return resolveAvailableChannel(channel, publication);
    }

    /**
     * 校验渠道并解析门户会话固定使用的发布版本。
     *
     * @param channel 渠道记录
     * @param publicationVersion 发布版本号
     * @return 已解析渠道
     */
    private ResolvedChannel resolveAvailableChannel(
            ChannelRecord channel,
            long publicationVersion) {
        agentDraftService.requireEnabled(channel.agentId());
        return resolveAvailableChannel(
                channel,
                publicationService.resolvePublishedRun(
                        channel.agentId(), publicationVersion));
    }

    /**
     * 解析渠道配置选择的当前或固定发布版本。
     *
     * @param channel 渠道记录
     * @return 发布执行数据
     */
    private PublishedExecution resolvePublication(ChannelRecord channel) {
        agentDraftService.requireEnabled(channel.agentId());
        if ("CURRENT".equals(channel.publicationMode())) {
            return publicationService.resolvePublishedRun(channel.agentId());
        }
        if ("OFFLINE".equals(channel.publicationStatus())) {
            throw unavailable(
                    "channel-publication-offline",
                    "渠道固定的发布版本已经下线");
        }
        return publicationService.resolvePublishedRun(
                channel.agentId(), channel.publicationVersion());
    }

    /**
     * 计算渠道和发布快照共同允许的知识库范围。
     *
     * @param channel 渠道记录
     * @param publication 发布执行数据
     * @return 已解析渠道
     */
    private ResolvedChannel resolveAvailableChannel(
            ChannelRecord channel,
            PublishedExecution publication) {
        Set<Long> knowledgeBaseScope = null;
        if (!channel.knowledgeBaseIds().isEmpty()) {
            knowledgeBaseScope = new LinkedHashSet<>(
                    publication.snapshot().knowledgeBaseIds());
            knowledgeBaseScope.retainAll(channel.knowledgeBaseIds());
            if (knowledgeBaseScope.isEmpty()) {
                throw unavailable(
                        "channel-knowledge-scope-empty",
                        channel.fallbackMessage() == null
                                ? "渠道没有可用知识库"
                                : channel.fallbackMessage());
            }
            knowledgeBaseScope = Set.copyOf(knowledgeBaseScope);
        }
        return new ResolvedChannel(channel, publication, knowledgeBaseScope);
    }

    /**
     * 拒绝停用渠道。
     *
     * @param channel 渠道记录
     */
    private void requireEnabledChannel(ChannelRecord channel) {
        if (!"ENABLED".equals(channel.status())) {
            throw unavailable("channel-unavailable", "渠道已停用");
        }
    }

    /**
     * 校验渠道访问策略所需的认证事实。
     *
     * @param channel 渠道记录
     * @param request 访问上下文
     */
    private void validateAccessPolicy(
            ChannelRecord channel,
            ChannelAccessRequest request) {
        switch (channel.accessPolicy()) {
            case "ANONYMOUS" -> {
                return;
            }
            case "LIGHT_IDENTITY" -> {
                if (blank(request.subjectKey())
                        || blank(request.subjectDisplayName())) {
                    throw forbidden(
                            "channel-light-identity-required",
                            "该渠道需要提供轻量身份");
                }
            }
            case "API_KEY" -> {
                if (request.apiKeyId() == null) {
                    throw forbidden(
                            "channel-api-key-required",
                            "该渠道需要有效的 API Key");
                }
            }
            case "SIGNED_CALLBACK" -> {
                if (!request.signedCallbackVerified()) {
                    throw forbidden(
                            "channel-signature-required",
                            "该渠道需要通过回调签名校验");
                }
            }
            default -> throw forbidden(
                    "channel-access-policy-invalid",
                    "渠道访问策略无效");
        }
    }

    /**
     * 校验客户端 IP 或 CIDR 白名单。
     *
     * @param channel 渠道记录
     * @param clientIp 客户端 IP
     */
    private void validateIpAllowlist(
            ChannelRecord channel,
            String clientIp) {
        List<String> allowlist = readStringList(channel.ipAllowlistJson());
        if (allowlist.isEmpty()) {
            return;
        }
        if (blank(clientIp)
                || allowlist.stream().noneMatch(rule -> matchesCidr(
                        clientIp.trim(), rule))) {
            throw forbidden(
                    "channel-ip-rejected",
                    "当前 IP 不在渠道白名单中");
        }
    }

    /**
     * 校验来源域名白名单。
     *
     * @param channel 渠道记录
     * @param origin HTTP Origin
     */
    private void validateDomainAllowlist(
            ChannelRecord channel,
            String origin) {
        List<String> allowlist = readStringList(
                channel.domainAllowlistJson());
        if (allowlist.isEmpty()) {
            if ("EMBED".equals(channel.channelType())) {
                throw forbidden(
                        "channel-origin-rejected",
                        "嵌入渠道未配置允许域名");
            }
            return;
        }
        String host = originHost(origin);
        if (host == null || allowlist.stream().noneMatch(
                rule -> matchesDomain(host, rule))) {
            throw forbidden(
                    "channel-origin-rejected",
                    "当前来源域名不在渠道白名单中");
        }
    }

    /**
     * 创建持久化会话主体。
     *
     * @param channel 渠道记录
     * @param request 访问上下文
     * @param sessionId 会话标识
     * @return 会话主体
     */
    private ConversationSubject subject(
            ChannelRecord channel,
            ChannelAccessRequest request,
            String sessionId) {
        String subjectType = request.externalConversationId() == null
                ? "ANONYMOUS"
                : "EXTERNAL";
        String subjectKey = blank(request.subjectKey())
                ? channel.channelKey() + ":" + sessionId
                : request.subjectKey().trim();
        return new ConversationSubject(
                subjectType,
                digest(subjectKey),
                blank(request.subjectDisplayName())
                        ? null
                        : request.subjectDisplayName().trim(),
                blank(request.externalConversationId())
                        ? null
                        : request.externalConversationId().trim());
    }

    /**
     * 判断一个 IP 是否命中精确地址或 CIDR。
     *
     * @param clientIp 客户端 IP
     * @param rule 白名单规则
     * @return 是否命中
     */
    private boolean matchesCidr(String clientIp, String rule) {
        try {
            String[] parts = rule.trim().split("/", 2);
            byte[] address = InetAddress.getByName(clientIp).getAddress();
            byte[] network = InetAddress.getByName(parts[0]).getAddress();
            if (address.length != network.length) {
                return false;
            }
            int prefix = parts.length == 1
                    ? address.length * 8
                    : Integer.parseInt(parts[1]);
            if (prefix < 0 || prefix > address.length * 8) {
                return false;
            }
            for (int index = 0; index < address.length; index++) {
                int remaining = prefix - index * 8;
                int mask = remaining >= 8
                        ? 0xFF
                        : remaining <= 0 ? 0 : 0xFF << (8 - remaining);
                if ((address[index] & mask) != (network[index] & mask)) {
                    return false;
                }
            }
            return true;
        } catch (Exception exception) {
            return false;
        }
    }

    /**
     * 判断来源主机是否命中精确域名或通配子域名。
     *
     * @param host 来源主机
     * @param rule 白名单规则
     * @return 是否命中
     */
    private boolean matchesDomain(String host, String rule) {
        String normalizedRule = rule.trim()
                .toLowerCase(Locale.ROOT);
        String ruleHost = originHost(normalizedRule);
        if (ruleHost != null) {
            normalizedRule = ruleHost;
        }
        if (normalizedRule.startsWith("*.")) {
            String suffix = normalizedRule.substring(1);
            return host.endsWith(suffix)
                    && host.length() > suffix.length();
        }
        return host.equals(normalizedRule);
    }

    /**
     * 从 Origin 或纯域名读取主机。
     *
     * @param origin 来源值
     * @return 小写主机或空值
     */
    private String originHost(String origin) {
        if (blank(origin)) {
            return null;
        }
        String normalized = origin.trim();
        try {
            URI uri = new URI(normalized.contains("://")
                    ? normalized
                    : "https://" + normalized);
            return uri.getHost() == null
                    ? null
                    : uri.getHost().toLowerCase(Locale.ROOT);
        } catch (URISyntaxException exception) {
            return null;
        }
    }

    /**
     * 读取 JSON 字符串数组。
     *
     * @param json JSON 文本
     * @return 字符串数组
     */
    private List<String> readStringList(String json) {
        try {
            JsonNode node = objectMapper.readTree(
                    json == null ? "[]" : json);
            if (!node.isArray()) {
                return List.of();
            }
            return java.util.stream.StreamSupport.stream(
                            node.spliterator(), false)
                    .filter(JsonNode::isTextual)
                    .map(JsonNode::asText)
                    .toList();
        } catch (JacksonException exception) {
            throw unavailable(
                    "channel-configuration-invalid",
                    "渠道白名单配置无效");
        }
    }

    /**
     * 查询必须存在的渠道。
     *
     * @param channelKey 渠道标识
     * @return 渠道记录
     */
    private ChannelRecord requireChannel(String channelKey) {
        return repository.findByKey(channelKey)
                .orElseThrow(() -> new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "channel-not-found",
                        "渠道不存在",
                        "请求的渠道不存在"));
    }

    /**
     * 计算不可逆主体摘要。
     *
     * @param value 原始主体
     * @return SHA-256 摘要
     */
    private String digest(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", exception);
        }
    }

    /**
     * 返回兼容 Web 渠道标识。
     *
     * @param agentId Agent 主键
     * @return 渠道标识
     */
    private String legacyChannelKey(long agentId) {
        return "legacy-web-" + agentId;
    }

    /**
     * 判断文本是否为空。
     *
     * @param value 文本
     * @return 是否为空
     */
    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 创建禁止访问异常。
     *
     * @param type 稳定错误类型
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException forbidden(
            String type,
            String detail) {
        return new HaozGptProblemException(
                HttpStatus.FORBIDDEN,
                type,
                "渠道访问被拒绝",
                detail);
    }

    /**
     * 创建渠道不可用异常。
     *
     * @param type 稳定错误类型
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException unavailable(
            String type,
            String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                type,
                "渠道不可用",
                detail);
    }

    public record ChannelAccessRequest(
            String clientIp,
            String origin,
            Long apiKeyId,
            String subjectKey,
            String subjectDisplayName,
            boolean signedCallbackVerified,
            String externalConversationId) {
    }

    public record PublicChannelView(
            String channelKey,
            String channelName,
            String channelType,
            long agentId,
            String agentName,
            String description,
            String welcomeMessage,
            List<String> suggestedQuestions,
            String accessPolicy) {
    }

    public record PublicConversationView(
            long id,
            String channelKey,
            long agentId,
            String agentName,
            long publicationVersion,
            String title,
            String sessionToken,
            OffsetDateTime sessionExpiresAt,
            String welcomeMessage,
            List<String> suggestedQuestions,
            List<PublicMessageView> messages,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record PublicMessageView(
            long id,
            String role,
            String content,
            OffsetDateTime createdAt,
            Long runId,
            JsonNode citations,
            String status,
            String requestId,
            Long durationMs) {
    }

    public record EmbedSessionView(
            PublicChannelView channel,
            PublicConversationView conversation,
            String componentVersion) {
    }

    public record CancellationView(long runId, String status) {
    }

    public record OfficialCallbackRun(long conversationId, long runId) {
    }

    public record ResolvedChannel(
            ChannelRecord channel,
            PublishedExecution publication,
            Set<Long> knowledgeBaseScope) {
    }

    private record PublicSessionCredential(
            long channelId,
            long conversationId,
            String sessionId,
            String origin,
            long expiresAtEpochSecond) {
    }

    private record PublicSessionContext(
            ChannelRecord channel,
            PublishedExecution publication,
            Set<Long> knowledgeBaseScope,
            PublicConversationRecord conversation,
            OffsetDateTime expiresAt) {
    }
}
