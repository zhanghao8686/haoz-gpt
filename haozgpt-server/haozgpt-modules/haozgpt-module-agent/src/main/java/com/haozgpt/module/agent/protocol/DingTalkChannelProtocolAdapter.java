package com.haozgpt.module.agent.protocol;

import com.haozgpt.module.agent.protocol.ChannelProtocolSupport.SecretValues;
import java.net.URI;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public final class DingTalkChannelProtocolAdapter
        implements ChannelProtocolAdapter {

    private final ObjectMapper objectMapper;
    private final ChannelProtocolHttpClient httpClient;

    /**
     * 创建钉钉协议适配器。
     *
     * @param objectMapper JSON 编解码器
     * @param httpClient 受限 HTTP 客户端
     */
    public DingTalkChannelProtocolAdapter(
            ObjectMapper objectMapper,
            ChannelProtocolHttpClient httpClient) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    /**
     * 返回钉钉渠道类型。
     *
     * @return 渠道类型
     */
    @Override
    public String channelType() {
        return "DINGTALK";
    }

    /**
     * 校验钉钉首版配置。
     *
     * @param context 协议配置
     */
    @Override
    public void validateConfiguration(ChannelProtocolContext context) {
        ChannelProtocolSupport.validateConfiguration(context, false);
        if (blank(ChannelProtocolSupport.secretValues(
                context.secret()).signingSecret())) {
            throw ChannelProtocolSupport.configurationInvalid(
                    "钉钉渠道密钥必须包含 signingSecret");
        }
    }

    /**
     * 钉钉消息回调不使用 GET 挑战。
     *
     * @param request 回调请求
     * @param context 协议配置
     * @return 不会返回
     */
    @Override
    public String verifyChallenge(
            ChannelProtocolRequest request,
            ChannelProtocolContext context) {
        throw new ChannelProtocolException(
                "channel-challenge-unsupported",
                "当前官方渠道不支持 GET 挑战",
                null,
                false);
    }

    /**
     * 验签并转换钉钉机器人消息。
     *
     * @param request 回调请求
     * @param context 协议配置
     * @return 统一渠道消息
     */
    @Override
    public ChannelInboundMessage receive(
            ChannelProtocolRequest request,
            ChannelProtocolContext context) {
        validateConfiguration(context);
        String timestamp =
                ChannelProtocolSupport.requireFreshTimestamp(request);
        SecretValues secret =
                ChannelProtocolSupport.secretValues(context.secret());
        ChannelProtocolSupport.verifyDingTalkSignature(
                ChannelProtocolSupport.first(
                        request.queryParameters(),
                        "sign"),
                timestamp,
                secret.signingSecret());
        ObjectNode payload = ChannelProtocolSupport.parseBody(
                objectMapper,
                request.body());
        String eventId = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.text(
                        payload,
                        "msgId",
                        "messageId"),
                "消息主键");
        String subject = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.text(
                        payload,
                        "senderStaffId",
                        "senderId"),
                "发送方标识");
        String conversation = ChannelProtocolSupport.firstNonBlank(
                ChannelProtocolSupport.text(
                        payload,
                        "conversationId",
                        "conversationTitle"),
                subject);
        String content = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.firstNonBlank(
                        payload.path("text").path("content").asString(null),
                        ChannelProtocolSupport.text(
                                payload,
                                "content")),
                "文本内容");
        String sessionWebhook = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.text(
                        payload,
                        "sessionWebhook"),
                "sessionWebhook");
        ObjectNode delivery = objectMapper.createObjectNode()
                .put("sessionWebhook", sessionWebhook);
        return new ChannelInboundMessage(
                eventId,
                subject,
                conversation,
                ChannelProtocolSupport.text(
                        payload,
                        "senderNick"),
                content,
                "success",
                delivery);
    }

    /**
     * 使用事件级 sessionWebhook 回复钉钉消息。
     *
     * @param context 协议配置
     * @param deliveryContext 事件级路由
     * @param content 最终回答
     * @return 投递结果
     */
    @Override
    public ChannelDeliveryResult sendReply(
            ChannelProtocolContext context,
            JsonNode deliveryContext,
            String content) {
        validateConfiguration(context);
        URI target;
        try {
            target = URI.create(
                    ChannelProtocolSupport.requiredMessageField(
                            ChannelProtocolSupport.text(
                                    deliveryContext,
                                    "sessionWebhook"),
                            "sessionWebhook"));
        } catch (IllegalArgumentException exception) {
            throw ChannelProtocolSupport.messageInvalid(
                    "钉钉 sessionWebhook 无效");
        }
        ObjectNode body = objectMapper.createObjectNode()
                .put("msgtype", "text");
        body.putObject("text").put("content", content);
        int status = httpClient.postJson(
                target,
                ChannelProtocolSupport.allowedHosts(context.config()),
                Map.of(HttpHeaders.ACCEPT, "application/json"),
                writeJson(body));
        ChannelProtocolSupport.requireSuccessfulReply(status);
        return new ChannelDeliveryResult(status);
    }

    /**
     * 序列化回复正文。
     *
     * @param value JSON 值
     * @return JSON 文本
     */
    private String writeJson(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new ChannelProtocolException(
                    "channel-reply-serialization-failed",
                    "官方渠道回复序列化失败",
                    null,
                    false);
        }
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
}
