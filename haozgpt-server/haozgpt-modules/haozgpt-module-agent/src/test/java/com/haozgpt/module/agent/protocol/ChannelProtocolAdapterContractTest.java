package com.haozgpt.module.agent.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolContext;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolRequest;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ChannelProtocolAdapterContractTest {

    private static final Instant RECEIVED_AT =
            Instant.parse("2026-08-20T12:00:00Z");
    private static final String TIMESTAMP =
            Long.toString(RECEIVED_AT.getEpochSecond());
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ChannelProtocolHttpClient httpClient =
            mock(ChannelProtocolHttpClient.class);

    /**
     * 验证企业微信回调签名和统一消息转换。
     */
    @Test
    void verifiesAndParsesWeComMessage() {
        String token = "wecom-token";
        String body = """
                <xml>
                    <MsgId>wecom-message-1</MsgId>
                    <FromUserName>zhangsan</FromUserName>
                    <Content>如何申请年假？</Content>
                    <ChatId>group-1</ChatId>
                </xml>
                """;
        var adapter = new WeComChannelProtocolAdapter(objectMapper, httpClient);
        var request = request(
                Map.of(
                        "timestamp", TIMESTAMP,
                        "nonce", "nonce-1",
                        "msg_signature", sha1(token, TIMESTAMP, "nonce-1")),
                body);

        var message = adapter.receive(
                request,
                context(token, "https://api.example.com/wecom/send"));

        assertThat(message.externalEventId()).isEqualTo("wecom-message-1");
        assertThat(message.externalSubjectId()).isEqualTo("zhangsan");
        assertThat(message.externalConversationId()).isEqualTo("group-1");
        assertThat(message.content()).isEqualTo("如何申请年假？");
    }

    /**
     * 验证微信公众号签名错误和过期时间戳都会被拒绝。
     */
    @Test
    void rejectsInvalidOrExpiredWechatOfficialSignature() {
        String token = "wechat-token";
        var adapter = new WeChatOfficialChannelProtocolAdapter(
                objectMapper, httpClient);
        String body = """
                <xml>
                    <MsgId>wechat-message-1</MsgId>
                    <FromUserName>openid-1</FromUserName>
                    <Content>固定发薪日是几号？</Content>
                </xml>
                """;
        ChannelProtocolContext context =
                context(token, "https://api.example.com/wechat/send");

        assertThatThrownBy(() -> adapter.receive(
                        request(
                                Map.of(
                                        "timestamp", TIMESTAMP,
                                        "nonce", "nonce-2",
                                        "signature", "wrong-signature"),
                                body),
                        context))
                .isInstanceOf(ChannelProtocolException.class)
                .hasMessage("官方回调签名校验失败");

        String expiredTimestamp =
                Long.toString(RECEIVED_AT.minusSeconds(301).getEpochSecond());
        assertThatThrownBy(() -> adapter.receive(
                        request(
                                Map.of(
                                        "timestamp", expiredTimestamp,
                                        "nonce", "nonce-2",
                                        "signature", sha1(
                                                token,
                                                expiredTimestamp,
                                                "nonce-2")),
                                body),
                        context))
                .isInstanceOf(ChannelProtocolException.class)
                .hasMessage("官方回调时间戳已过期");
    }

    /**
     * 验证微信小程序 JSON 消息转换和消息主键提取。
     */
    @Test
    void parsesWechatMiniProgramJsonMessage() {
        String token = "mini-token";
        var adapter = new WeChatMiniProgramChannelProtocolAdapter(
                objectMapper, httpClient);
        String body = """
                {
                  "MsgId": "mini-message-1",
                  "FromUserName": "mini-openid-1",
                  "Content": "帮我查询报销制度"
                }
                """;
        var request = request(
                Map.of(
                        "timestamp", TIMESTAMP,
                        "nonce", "nonce-3",
                        "signature", sha1(token, TIMESTAMP, "nonce-3")),
                body);

        var message = adapter.receive(
                request,
                context(token, "https://api.example.com/mini/send"));

        assertThat(message.externalEventId()).isEqualTo("mini-message-1");
        assertThat(message.externalConversationId()).isEqualTo("mini-openid-1");
        assertThat(message.content()).isEqualTo("帮我查询报销制度");
    }

    /**
     * 验证钉钉签名、会话 Webhook 和文本消息转换。
     */
    @Test
    void verifiesAndParsesDingTalkMessage() throws Exception {
        String secret = "ding-secret";
        String sign = URLEncoder.encode(
                hmacSha256Base64(TIMESTAMP + "\n" + secret, secret),
                StandardCharsets.UTF_8);
        var adapter = new DingTalkChannelProtocolAdapter(
                objectMapper, httpClient);
        String body = """
                {
                  "msgId": "ding-message-1",
                  "conversationId": "ding-conversation-1",
                  "senderStaffId": "staff-1",
                  "senderNick": "张三",
                  "text": {"content": "如何申请出差？"},
                  "sessionWebhook": "https://oapi.dingtalk.com/robot/sendBySession"
                }
                """;

        var message = adapter.receive(
                request(
                        Map.of("timestamp", TIMESTAMP, "sign", sign),
                        body),
                context(secret, null));

        assertThat(message.externalEventId()).isEqualTo("ding-message-1");
        assertThat(message.externalConversationId())
                .isEqualTo("ding-conversation-1");
        assertThat(message.subjectDisplayName()).isEqualTo("张三");
        assertThat(message.deliveryContext().path("sessionWebhook").asString())
                .isEqualTo("https://oapi.dingtalk.com/robot/sendBySession");
    }

    /**
     * 创建协议请求。
     *
     * @param query 查询参数
     * @param body 请求正文
     * @return 协议请求
     */
    private ChannelProtocolRequest request(
            Map<String, String> query,
            String body) {
        return new ChannelProtocolRequest(
                query,
                Map.of(),
                body,
                RECEIVED_AT);
    }

    /**
     * 创建首版协议配置。
     *
     * @param secret 解密后的渠道密钥
     * @param replyUrl 回复地址
     * @return 协议配置
     */
    private ChannelProtocolContext context(
            String secret,
            String replyUrl) {
        var config = objectMapper.createObjectNode();
        config.putArray("allowedHosts")
                .add("api.example.com")
                .add("oapi.dingtalk.com");
        if (replyUrl != null) {
            config.put("replyUrl", replyUrl);
        }
        return new ChannelProtocolContext(1, config, secret);
    }

    /**
     * 计算微信系列协议使用的排序 SHA-1。
     *
     * @param values 签名字段
     * @return 小写十六进制签名
     */
    private String sha1(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            List<String> sorted = java.util.Arrays.stream(values)
                    .sorted()
                    .toList();
            return HexFormat.of().formatHex(digest.digest(
                    String.join("", sorted).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /**
     * 计算钉钉 HMAC-SHA256 Base64 签名。
     *
     * @param value 待签名文本
     * @param secret 密钥
     * @return Base64 签名
     */
    private String hmacSha256Base64(
            String value,
            String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(
                secret.getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"));
        return Base64.getEncoder().encodeToString(
                mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    }
}
