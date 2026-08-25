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
public final class WeComChannelProtocolAdapter
        implements ChannelProtocolAdapter {

    private final ObjectMapper objectMapper;
    private final ChannelProtocolHttpClient httpClient;

    /**
     * 创建企业微信协议适配器。
     *
     * @param objectMapper JSON 编解码器
     * @param httpClient 受限 HTTP 客户端
     */
    public WeComChannelProtocolAdapter(
            ObjectMapper objectMapper,
            ChannelProtocolHttpClient httpClient) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    /**
     * 返回企业微信渠道类型。
     *
     * @return 渠道类型
     */
    @Override
    public String channelType() {
        return "WE_COM";
    }

    /**
     * 校验企业微信首版配置。
     *
     * @param context 协议配置
     */
    @Override
    public void validateConfiguration(ChannelProtocolContext context) {
        ChannelProtocolSupport.validateConfiguration(context, true);
        if (blank(ChannelProtocolSupport.secretValues(
                context.secret()).token())) {
            throw ChannelProtocolSupport.configurationInvalid(
                    "企业微信回调密钥必须包含 token");
        }
    }

    /**
     * 校验并解密企业微信绑定挑战。
     *
     * @param request 回调请求
     * @param context 协议配置
     * @return 明文挑战
     */
    @Override
    public String verifyChallenge(
            ChannelProtocolRequest request,
            ChannelProtocolContext context) {
        validateConfiguration(context);
        String timestamp =
                ChannelProtocolSupport.requireFreshTimestamp(request);
        String nonce = ChannelProtocolSupport.first(
                request.queryParameters(),
                "nonce");
        String echo = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.first(
                        request.queryParameters(),
                        "echostr"),
                "echostr");
        SecretValues secret =
                ChannelProtocolSupport.secretValues(context.secret());
        ChannelProtocolSupport.verifySha1(
                ChannelProtocolSupport.first(
                        request.queryParameters(),
                        "msg_signature",
                        "msgSignature"),
                secret.token(),
                timestamp,
                nonce,
                echo);
        return blank(secret.encodingAesKey())
                ? echo
                : ChannelProtocolSupport.decryptWechatMessage(
                        echo,
                        secret.encodingAesKey(),
                        secret.receiverId());
    }

    /**
     * 验签、解密并转换企业微信文本消息。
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
        SecretValues secret =
                ChannelProtocolSupport.secretValues(context.secret());
        String plaintext =
                ChannelProtocolSupport.verifyAndDecryptWechatBody(
                        objectMapper,
                        request,
                        secret.token(),
                        secret.encodingAesKey(),
                        secret.receiverId(),
                        "msg_signature");
        ObjectNode payload =
                ChannelProtocolSupport.parseBody(objectMapper, plaintext);
        String subject = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.text(
                        payload,
                        "FromUserName",
                        "fromUserName",
                        "UserID",
                        "userId"),
                "发送方标识");
        String eventId = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.text(
                        payload,
                        "MsgId",
                        "msgId"),
                "消息主键");
        String conversation = ChannelProtocolSupport.firstNonBlank(
                ChannelProtocolSupport.text(
                        payload,
                        "ChatId",
                        "chatId",
                        "ExternalUserID",
                        "externalUserId"),
                subject);
        String content = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.firstNonBlank(
                        ChannelProtocolSupport.text(
                                payload,
                                "Content",
                                "content"),
                        payload.path("text").path("content").asString(null)),
                "文本内容");
        ObjectNode delivery = objectMapper.createObjectNode()
                .put("toUser", subject);
        return new ChannelInboundMessage(
                eventId,
                subject,
                conversation,
                null,
                content,
                "success",
                delivery);
    }

    /**
     * 调用企业微信文本回复地址。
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
        String toUser = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.text(
                        deliveryContext,
                        "toUser"),
                "回复接收方");
        SecretValues secret =
                ChannelProtocolSupport.secretValues(context.secret());
        URI target = ChannelProtocolSupport.appendAccessToken(
                ChannelProtocolSupport.replyUrl(context.config()),
                secret.accessToken());
        ObjectNode body = objectMapper.createObjectNode()
                .put("touser", toUser)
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
