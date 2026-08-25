package com.haozgpt.module.agent.protocol;

import com.haozgpt.module.agent.protocol.ChannelProtocolSupport.SecretValues;
import java.net.URI;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

abstract class AbstractWeChatChannelProtocolAdapter
        implements ChannelProtocolAdapter {

    private final ObjectMapper objectMapper;
    private final ChannelProtocolHttpClient httpClient;

    /**
     * 创建微信系列渠道适配器。
     *
     * @param objectMapper JSON 编解码器
     * @param httpClient 受限 HTTP 客户端
     */
    AbstractWeChatChannelProtocolAdapter(
            ObjectMapper objectMapper,
            ChannelProtocolHttpClient httpClient) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    /**
     * 校验微信系列首版配置。
     *
     * @param context 协议配置
     */
    @Override
    public void validateConfiguration(ChannelProtocolContext context) {
        ChannelProtocolSupport.validateConfiguration(context, true);
        if (blank(ChannelProtocolSupport.secretValues(
                context.secret()).token())) {
            throw ChannelProtocolSupport.configurationInvalid(
                    "微信回调密钥必须包含 token");
        }
    }

    /**
     * 校验微信服务器绑定挑战。
     *
     * @param request 回调请求
     * @param context 协议配置
     * @return echostr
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
        String echo = ChannelProtocolSupport.first(
                request.queryParameters(),
                "echostr");
        SecretValues secret =
                ChannelProtocolSupport.secretValues(context.secret());
        ChannelProtocolSupport.verifySha1(
                ChannelProtocolSupport.first(
                        request.queryParameters(),
                        "signature"),
                secret.token(),
                timestamp,
                nonce);
        return ChannelProtocolSupport.requiredMessageField(
                echo,
                "echostr");
    }

    /**
     * 验签、解密并转换微信文本消息。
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
                        "signature");
        ObjectNode payload =
                ChannelProtocolSupport.parseBody(objectMapper, plaintext);
        String subject = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.text(
                        payload,
                        "FromUserName",
                        "fromUserName",
                        "OpenId",
                        "openId"),
                "发送方标识");
        String eventId = ChannelProtocolSupport.requiredMessageField(
                ChannelProtocolSupport.text(
                        payload,
                        "MsgId",
                        "msgId"),
                "消息主键");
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
                subject,
                null,
                content,
                "success",
                delivery);
    }

    /**
     * 调用微信系列文本消息回复地址。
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
