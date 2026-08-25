package com.haozgpt.module.agent.protocol;

import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolContext;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolRequest;
import java.io.StringReader;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

final class ChannelProtocolSupport {

    private static final Duration CALLBACK_TOLERANCE = Duration.ofMinutes(5);

    private ChannelProtocolSupport() {
    }

    /**
     * 校验首版配置和必填回复目标。
     *
     * @param context 协议配置
     * @param replyUrlRequired 是否要求固定回复地址
     */
    static void validateConfiguration(
            ChannelProtocolContext context,
            boolean replyUrlRequired) {
        if (context == null
                || context.schemaVersion() != 1
                || context.config() == null
                || !context.config().isObject()) {
            throw configurationInvalid("仅支持渠道配置 Schema 1");
        }
        secretValues(context.secret());
        Set<String> allowedHosts = allowedHosts(context.config());
        if (allowedHosts.isEmpty()) {
            throw configurationInvalid("官方渠道必须配置 allowedHosts");
        }
        if (replyUrlRequired) {
            URI replyUrl = replyUrl(context.config());
            if (!allowedHosts.contains(
                    replyUrl.getHost().toLowerCase(Locale.ROOT))) {
                throw configurationInvalid("replyUrl 主机必须包含在 allowedHosts 中");
            }
        }
    }

    /**
     * 校验回调时间窗口。
     *
     * @param request 协议请求
     * @return 原始时间戳
     */
    static String requireFreshTimestamp(ChannelProtocolRequest request) {
        String timestamp = first(
                request.queryParameters(),
                "timestamp",
                "timeStamp");
        if (blank(timestamp) || request.receivedAt() == null) {
            throw signatureInvalid();
        }
        long epochSeconds;
        try {
            long raw = Long.parseLong(timestamp);
            epochSeconds = raw > 9_999_999_999L ? raw / 1000L : raw;
        } catch (NumberFormatException exception) {
            throw signatureInvalid();
        }
        if (Math.abs(request.receivedAt().getEpochSecond() - epochSeconds)
                > CALLBACK_TOLERANCE.toSeconds()) {
            throw new ChannelProtocolException(
                    "channel-callback-expired",
                    "官方回调时间戳已过期",
                    null,
                    false);
        }
        return timestamp;
    }

    /**
     * 校验微信系列排序 SHA-1 签名。
     *
     * @param actual 实际签名
     * @param values 签名字段
     */
    static void verifySha1(String actual, String... values) {
        if (blank(actual)
                || !constantTimeEquals(actual.trim(), sha1(values))) {
            throw signatureInvalid();
        }
    }

    /**
     * 校验钉钉 HMAC-SHA256 签名。
     *
     * @param actual 实际签名
     * @param timestamp 时间戳
     * @param secret 签名密钥
     */
    static void verifyDingTalkSignature(
            String actual,
            String timestamp,
            String secret) {
        if (blank(actual)) {
            throw signatureInvalid();
        }
        String decoded = URLDecoder.decode(
                actual,
                StandardCharsets.UTF_8);
        String expected = hmacSha256Base64(
                timestamp + "\n" + secret,
                secret);
        if (!constantTimeEquals(decoded, expected)) {
            throw signatureInvalid();
        }
    }

    /**
     * 解析 JSON 或安全 XML 正文。
     *
     * @param objectMapper JSON 编解码器
     * @param body 原始正文
     * @return 扁平协议对象
     */
    static ObjectNode parseBody(
            ObjectMapper objectMapper,
            String body) {
        if (blank(body)) {
            throw messageInvalid("官方回调正文不能为空");
        }
        String normalized = body.trim();
        if (normalized.startsWith("{")) {
            try {
                JsonNode node = objectMapper.readTree(normalized);
                if (node.isObject()) {
                    return (ObjectNode) node;
                }
            } catch (JacksonException exception) {
                throw messageInvalid("官方回调 JSON 格式无效");
            }
            throw messageInvalid("官方回调 JSON 必须是对象");
        }
        try {
            DocumentBuilderFactory factory =
                    DocumentBuilderFactory.newInstance();
            factory.setFeature(
                    "http://apache.org/xml/features/disallow-doctype-decl",
                    true);
            factory.setFeature(
                    "http://xml.org/sax/features/external-general-entities",
                    false);
            factory.setFeature(
                    "http://xml.org/sax/features/external-parameter-entities",
                    false);
            factory.setExpandEntityReferences(false);
            Element root = factory.newDocumentBuilder()
                    .parse(new InputSource(new StringReader(normalized)))
                    .getDocumentElement();
            ObjectNode result = objectMapper.createObjectNode();
            for (int index = 0;
                    index < root.getChildNodes().getLength();
                    index++) {
                if (root.getChildNodes().item(index) instanceof Element element) {
                    result.put(
                            element.getTagName(),
                            element.getTextContent());
                }
            }
            return result;
        } catch (ChannelProtocolException exception) {
            throw exception;
        } catch (Exception exception) {
            throw messageInvalid("官方回调 XML 格式无效");
        }
    }

    /**
     * 解密微信系列加密正文，明文正文保持不变。
     *
     * @param objectMapper JSON 编解码器
     * @param request 回调请求
     * @param token 回调 Token
     * @param encodingAesKey 可选 EncodingAESKey
     * @param receiverId 可选接收方标识
     * @param signatureParameter 签名参数名
     * @return 明文正文
     */
    static String verifyAndDecryptWechatBody(
            ObjectMapper objectMapper,
            ChannelProtocolRequest request,
            String token,
            String encodingAesKey,
            String receiverId,
            String signatureParameter) {
        String timestamp = requireFreshTimestamp(request);
        String nonce = first(request.queryParameters(), "nonce");
        ObjectNode envelope = parseBody(objectMapper, request.body());
        String encrypted = text(envelope, "Encrypt", "encrypt");
        String actualSignature = first(
                request.queryParameters(),
                signatureParameter,
                "signature");
        if (blank(encrypted)) {
            verifySha1(actualSignature, token, timestamp, nonce);
            return request.body();
        }
        verifySha1(
                actualSignature,
                token,
                timestamp,
                nonce,
                encrypted);
        if (blank(encodingAesKey)) {
            throw configurationInvalid("加密回调缺少 encodingAesKey");
        }
        return decryptWechatMessage(
                encrypted,
                encodingAesKey,
                receiverId);
    }

    /**
     * 解密微信 AES-CBC 消息并校验接收方。
     *
     * @param encrypted Base64 密文
     * @param encodingAesKey EncodingAESKey
     * @param receiverId 预期接收方标识
     * @return 明文消息
     */
    static String decryptWechatMessage(
            String encrypted,
            String encodingAesKey,
            String receiverId) {
        try {
            byte[] key = Base64.getDecoder().decode(encodingAesKey + "=");
            if (key.length != 32) {
                throw configurationInvalid("encodingAesKey 长度无效");
            }
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(key, 0, 16));
            byte[] decrypted = removePkcs7Padding(cipher.doFinal(
                    Base64.getDecoder().decode(encrypted)));
            if (decrypted.length < 20) {
                throw messageInvalid("加密回调正文长度无效");
            }
            int messageLength = ByteBuffer.wrap(
                            decrypted,
                            16,
                            4)
                    .getInt();
            if (messageLength < 0
                    || 20 + messageLength > decrypted.length) {
                throw messageInvalid("加密回调正文长度无效");
            }
            String message = new String(
                    decrypted,
                    20,
                    messageLength,
                    StandardCharsets.UTF_8);
            String actualReceiver = new String(
                    decrypted,
                    20 + messageLength,
                    decrypted.length - 20 - messageLength,
                    StandardCharsets.UTF_8);
            if (!blank(receiverId)
                    && !constantTimeEquals(receiverId, actualReceiver)) {
                throw messageInvalid("加密回调接收方不匹配");
            }
            return message;
        } catch (ChannelProtocolException exception) {
            throw exception;
        } catch (Exception exception) {
            throw messageInvalid("加密回调解密失败");
        }
    }

    /**
     * 读取解密密钥中的固定字段。
     *
     * @param secret 明文密钥或 JSON 密钥对象
     * @return 规范化密钥
     */
    static SecretValues secretValues(String secret) {
        if (blank(secret)) {
            throw configurationInvalid("官方渠道密钥不能为空");
        }
        String normalized = secret.trim();
        if (!normalized.startsWith("{")) {
            return new SecretValues(
                    normalized,
                    normalized,
                    null,
                    null,
                    null);
        }
        try {
            JsonNode node = new ObjectMapper().readTree(normalized);
            if (!node.isObject()) {
                throw configurationInvalid("官方渠道密钥 JSON 必须是对象");
            }
            return new SecretValues(
                    text(node, "token"),
                    firstNonBlank(
                            text(node, "signingSecret"),
                            text(node, "secret")),
                    text(node, "encodingAesKey"),
                    firstNonBlank(
                            text(node, "receiverId"),
                            text(node, "corpId"),
                            text(node, "appId")),
                    text(node, "accessToken"));
        } catch (JacksonException exception) {
            throw configurationInvalid("官方渠道密钥 JSON 格式无效");
        }
    }

    /**
     * 读取固定回复地址。
     *
     * @param config 渠道配置
     * @return 回复地址
     */
    static URI replyUrl(JsonNode config) {
        String value = text(config, "replyUrl");
        try {
            URI uri = URI.create(value);
            if (!Set.of("http", "https").contains(
                    uri.getScheme().toLowerCase(Locale.ROOT))
                    || uri.getHost() == null
                    || uri.getUserInfo() != null) {
                throw configurationInvalid("replyUrl 必须是有效 HTTP 或 HTTPS 地址");
            }
            return uri;
        } catch (NullPointerException | IllegalArgumentException exception) {
            throw configurationInvalid("replyUrl 必须是有效 HTTP 或 HTTPS 地址");
        }
    }

    /**
     * 读取渠道允许的目标主机。
     *
     * @param config 渠道配置
     * @return 允许主机
     */
    static Set<String> allowedHosts(JsonNode config) {
        JsonNode values = config == null
                ? null
                : config.get("allowedHosts");
        if (values == null || !values.isArray()) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        values.forEach(value -> {
            if (value.isTextual() && !value.asString().isBlank()) {
                result.add(value.asString().trim().toLowerCase(Locale.ROOT));
            }
        });
        return Set.copyOf(result);
    }

    /**
     * 为固定回复地址附加加密保存的访问令牌。
     *
     * @param uri 原回复地址
     * @param accessToken 可选访问令牌
     * @return 最终地址
     */
    static URI appendAccessToken(
            URI uri,
            String accessToken) {
        if (blank(accessToken)) {
            return uri;
        }
        String separator = blank(uri.getQuery()) ? "?" : "&";
        return URI.create(uri
                + separator
                + "access_token="
                + URLEncoder.encode(accessToken, StandardCharsets.UTF_8));
    }

    /**
     * 校验回复 HTTP 状态并转换为稳定异常。
     *
     * @param status HTTP 状态码
     */
    static void requireSuccessfulReply(int status) {
        if (status >= 200 && status < 300) {
            return;
        }
        boolean retryable = status == 408
                || status == 429
                || status >= 500;
        throw new ChannelProtocolException(
                "channel-reply-rejected",
                "官方渠道回复返回非成功状态",
                status,
                retryable);
    }

    /**
     * 从 JSON 对象读取第一个非空文本。
     *
     * @param node JSON 对象
     * @param names 候选字段
     * @return 文本或空值
     */
    static String text(JsonNode node, String... names) {
        if (node == null) {
            return null;
        }
        for (String name : names) {
            JsonNode value = node.get(name);
            if (value != null
                    && value.isValueNode()
                    && !value.asString().isBlank()) {
                return value.asString().trim();
            }
        }
        return null;
    }

    /**
     * 从映射读取第一个非空值。
     *
     * @param values 映射
     * @param names 候选键
     * @return 文本或空值
     */
    static String first(
            Map<String, String> values,
            String... names) {
        if (values == null) {
            return null;
        }
        for (String name : names) {
            String value = values.get(name);
            if (!blank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    /**
     * 返回第一个非空文本。
     *
     * @param values 候选文本
     * @return 文本或空值
     */
    static String firstNonBlank(String... values) {
        return Arrays.stream(values)
                .filter(value -> !blank(value))
                .findFirst()
                .orElse(null);
    }

    /**
     * 要求统一消息必填字段存在。
     *
     * @param value 原字段
     * @param fieldName 字段名
     * @return 非空文本
     */
    static String requiredMessageField(
            String value,
            String fieldName) {
        if (blank(value)) {
            throw messageInvalid("官方回调缺少" + fieldName);
        }
        return value.trim();
    }

    /**
     * 计算正文 SHA-256 摘要。
     *
     * @param value 正文
     * @return 十六进制摘要
     */
    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                            value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前运行环境不支持 SHA-256", exception);
        }
    }

    /**
     * 创建配置错误。
     *
     * @param message 脱敏说明
     * @return 协议异常
     */
    static ChannelProtocolException configurationInvalid(String message) {
        return new ChannelProtocolException(
                "channel-protocol-config-invalid",
                message,
                null,
                false);
    }

    /**
     * 创建消息格式错误。
     *
     * @param message 脱敏说明
     * @return 协议异常
     */
    static ChannelProtocolException messageInvalid(String message) {
        return new ChannelProtocolException(
                "channel-callback-message-invalid",
                message,
                null,
                false);
    }

    /**
     * 创建签名错误。
     *
     * @return 协议异常
     */
    private static ChannelProtocolException signatureInvalid() {
        return new ChannelProtocolException(
                "channel-callback-signature-invalid",
                "官方回调签名校验失败",
                null,
                false);
    }

    /**
     * 计算排序 SHA-1。
     *
     * @param values 签名字段
     * @return 小写十六进制
     */
    private static String sha1(String... values) {
        try {
            List<String> sorted = new ArrayList<>(Arrays.asList(values));
            sorted.sort(String::compareTo);
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-1").digest(
                            String.join("", sorted)
                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前运行环境不支持 SHA-1", exception);
        }
    }

    /**
     * 计算 HMAC-SHA256 Base64。
     *
     * @param value 待签名文本
     * @param secret 密钥
     * @return Base64 签名
     */
    private static String hmacSha256Base64(
            String value,
            String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            return Base64.getEncoder().encodeToString(
                    mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("当前运行环境不支持 HMAC-SHA256", exception);
        }
    }

    /**
     * 使用常量时间比较签名。
     *
     * @param left 左值
     * @param right 右值
     * @return 是否相等
     */
    private static boolean constantTimeEquals(
            String left,
            String right) {
        return left != null
                && right != null
                && MessageDigest.isEqual(
                        left.getBytes(StandardCharsets.UTF_8),
                        right.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 移除微信 PKCS#7 填充。
     *
     * @param value 解密字节
     * @return 去填充字节
     */
    private static byte[] removePkcs7Padding(byte[] value) {
        if (value.length == 0) {
            throw messageInvalid("加密回调填充无效");
        }
        int padding = Byte.toUnsignedInt(value[value.length - 1]);
        if (padding < 1 || padding > 32 || padding > value.length) {
            throw messageInvalid("加密回调填充无效");
        }
        for (int index = value.length - padding;
                index < value.length;
                index++) {
            if (Byte.toUnsignedInt(value[index]) != padding) {
                throw messageInvalid("加密回调填充无效");
            }
        }
        return Arrays.copyOf(value, value.length - padding);
    }

    /**
     * 判断文本是否为空。
     *
     * @param value 文本
     * @return 是否为空
     */
    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 解密后的渠道密钥字段。
     *
     * @param token 微信系列回调 Token
     * @param signingSecret 钉钉签名密钥
     * @param encodingAesKey 微信 EncodingAESKey
     * @param receiverId 微信接收方标识
     * @param accessToken 回复访问令牌
     */
    record SecretValues(
            String token,
            String signingSecret,
            String encodingAesKey,
            String receiverId,
            String accessToken) {
    }
}
