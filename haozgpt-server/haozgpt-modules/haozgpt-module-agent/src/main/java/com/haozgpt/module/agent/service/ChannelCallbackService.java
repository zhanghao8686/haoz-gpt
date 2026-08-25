package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelInboundMessage;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolContext;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolRequest;
import com.haozgpt.module.agent.protocol.ChannelProtocolException;
import com.haozgpt.module.agent.protocol.ChannelProtocolRegistry;
import com.haozgpt.module.agent.repository.ChannelReplyDeliveryRepository;
import com.haozgpt.module.agent.repository.ChannelRepository;
import com.haozgpt.module.agent.repository.ChannelRepository.ChannelRecord;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.web.error.HaozGptProblemException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class ChannelCallbackService {

    private static final Set<String> OFFICIAL_CHANNEL_TYPES = Set.of(
            "WE_COM",
            "DINGTALK",
            "WECHAT_OFFICIAL",
            "WECHAT_MINI_PROGRAM");

    private final ChannelRepository channelRepository;
    private final ChannelAccessGateway channelAccessGateway;
    private final ChannelReplyDeliveryRepository deliveryRepository;
    private final ChannelProtocolRegistry protocolRegistry;
    private final AesGcmCredentialCipher credentialCipher;
    private final ObjectMapper objectMapper;

    /**
     * 创建官方渠道回调服务。
     *
     * @param channelRepository 渠道仓储
     * @param channelAccessGateway 渠道访问网关
     * @param deliveryRepository 回复投递仓储
     * @param protocolRegistry 协议适配器注册表
     * @param credentialCipher 凭证加密器
     * @param objectMapper JSON 编解码器
     */
    public ChannelCallbackService(
            ChannelRepository channelRepository,
            ChannelAccessGateway channelAccessGateway,
            ChannelReplyDeliveryRepository deliveryRepository,
            ChannelProtocolRegistry protocolRegistry,
            AesGcmCredentialCipher credentialCipher,
            ObjectMapper objectMapper) {
        this.channelRepository = channelRepository;
        this.channelAccessGateway = channelAccessGateway;
        this.deliveryRepository = deliveryRepository;
        this.protocolRegistry = protocolRegistry;
        this.credentialCipher = credentialCipher;
        this.objectMapper = objectMapper;
    }

    /**
     * 校验官方平台首次绑定挑战。
     *
     * @param channelKey 渠道标识
     * @param request 协议请求
     * @return 挑战响应
     */
    public String verifyChallenge(
            String channelKey,
            ChannelProtocolRequest request) {
        ChannelRecord channel = requireOfficialChannel(channelKey);
        try {
            ChannelProtocolAdapter adapter =
                    protocolRegistry.require(channel.channelType());
            return adapter.verifyChallenge(
                    request,
                    protocolContext(channel));
        } catch (ChannelProtocolException exception) {
            throw callbackProblem(exception);
        }
    }

    /**
     * 验签并幂等处理一条官方渠道消息。
     *
     * @param channelKey 渠道标识
     * @param request 协议请求
     * @param requestId 请求标识
     * @param clientIp 回调来源 IP
     * @return 协议立即响应
     */
    @Transactional
    public CallbackResult handleMessage(
            String channelKey,
            ChannelProtocolRequest request,
            String requestId,
            String clientIp) {
        ChannelRecord channel = requireOfficialChannel(channelKey);
        ChannelInboundMessage inbound;
        try {
            inbound = protocolRegistry.require(channel.channelType())
                    .receive(request, protocolContext(channel));
        } catch (ChannelProtocolException exception) {
            throw callbackProblem(exception);
        }
        var reservation = channelRepository.reserveCallbackEvent(
                channel.id(),
                channel.agentId(),
                inbound.externalEventId(),
                requestId,
                digest(request.body() == null ? "" : request.body()),
                digest(inbound.externalSubjectId()),
                channel.rateLimitPerMinute(),
                channel.dailyQuota(),
                OffsetDateTime.now(ZoneOffset.UTC));
        if (reservation.quotaExceeded()) {
            throw new HaozGptProblemException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "channel-rate-limit-exceeded",
                    "渠道请求过于频繁",
                    "渠道分钟限流或每日额度已经用尽");
        }
        if (!reservation.accepted()) {
            return new CallbackResult(
                    inbound.acknowledgment(),
                    reservation.runId(),
                    true);
        }
        ChannelAccessGateway.OfficialCallbackRun run =
                channelAccessGateway.startOfficialCallbackRun(
                        channelKey,
                        inbound.content(),
                        inbound.externalSubjectId(),
                        inbound.subjectDisplayName(),
                        inbound.externalConversationId(),
                        requestId,
                        clientIp);
        deliveryRepository.createWaiting(
                channel.id(),
                run.conversationId(),
                run.runId(),
                encryptDeliveryContext(inbound.deliveryContext()));
        channelRepository.attachCallbackRun(
                requestId,
                run.conversationId(),
                run.runId(),
                HttpStatus.OK.value());
        return new CallbackResult(
                inbound.acknowledgment(),
                run.runId(),
                false);
    }

    /**
     * 查询并校验启用的官方签名回调渠道。
     *
     * @param channelKey 渠道标识
     * @return 渠道记录
     */
    private ChannelRecord requireOfficialChannel(String channelKey) {
        ChannelRecord channel = channelRepository.findByKey(channelKey)
                .orElseThrow(() -> new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "channel-not-found",
                        "渠道不存在",
                        "请求的渠道不存在"));
        if (!OFFICIAL_CHANNEL_TYPES.contains(channel.channelType())
                || !"SIGNED_CALLBACK".equals(channel.accessPolicy())
                || !"ENABLED".equals(channel.status())) {
            throw new HaozGptProblemException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "channel-unavailable",
                    "渠道不可用",
                    "当前渠道不能接收官方平台回调");
        }
        return channel;
    }

    /**
     * 解密并组装渠道协议上下文。
     *
     * @param channel 渠道记录
     * @return 协议上下文
     */
    private ChannelProtocolContext protocolContext(ChannelRecord channel) {
        try {
            JsonNode config = objectMapper.readTree(
                    channel.configJson() == null
                            ? "{}"
                            : channel.configJson());
            return new ChannelProtocolContext(
                    channel.configSchemaVersion(),
                    config,
                    credentialCipher.decrypt(channel.encryptedSecret()));
        } catch (JacksonException | IllegalStateException exception) {
            throw new HaozGptProblemException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "channel-configuration-invalid",
                    "渠道配置无效",
                    "官方渠道配置或密钥无法读取");
        }
    }

    /**
     * 加密事件级回复路由。
     *
     * @param deliveryContext 回复路由
     * @return 加密文本
     */
    private String encryptDeliveryContext(JsonNode deliveryContext) {
        try {
            JsonNode safeContext = deliveryContext == null
                    ? objectMapper.createObjectNode()
                    : deliveryContext;
            return credentialCipher.encrypt(
                    objectMapper.writeValueAsString(safeContext));
        } catch (JacksonException exception) {
            throw new HaozGptProblemException(
                    HttpStatus.BAD_REQUEST,
                    "channel-callback-message-invalid",
                    "官方回调消息无效",
                    "官方回调回复路由无法读取");
        }
    }

    /**
     * 计算不可逆 SHA-256 摘要。
     *
     * @param value 原始文本
     * @return 十六进制摘要
     */
    private String digest(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                            value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", exception);
        }
    }

    /**
     * 将协议异常转换为公开且稳定的问题响应。
     *
     * @param exception 协议异常
     * @return 问题响应
     */
    private HaozGptProblemException callbackProblem(
            ChannelProtocolException exception) {
        HttpStatus status = exception.errorType().contains("signature")
                ? HttpStatus.FORBIDDEN
                : exception.errorType().contains("message")
                        ? HttpStatus.BAD_REQUEST
                        : HttpStatus.UNPROCESSABLE_CONTENT;
        return new HaozGptProblemException(
                status,
                exception.errorType(),
                "官方回调处理失败",
                exception.getMessage());
    }

    public record CallbackResult(
            String acknowledgment,
            Long runId,
            boolean duplicate) {
    }
}
