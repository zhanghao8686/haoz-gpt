package com.haozgpt.module.knowledge.document;

import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 实现通用、安全且可模拟的 MinerU HTTP 文档解析契约。
 */
@Component
public class MineruHttpDocumentParserAdapter implements DocumentParserAdapter {

    private static final int DEFAULT_TIMEOUT_MILLIS = 30_000;
    private static final int DEFAULT_MAX_FILE_BYTES = 20 * 1024 * 1024;
    private static final int DEFAULT_MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private static final int ABSOLUTE_MAX_FILE_BYTES = 50 * 1024 * 1024;
    private static final int ABSOLUTE_MAX_RESPONSE_BYTES = 16 * 1024 * 1024;
    private static final Set<String> DEFAULT_CONTENT_TYPES = Set.of(
            "text/markdown",
            "text/plain",
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    private final PublicHttpTargetPolicy targetPolicy;
    private final ObjectMapper objectMapper;

    /**
     * 创建 MinerU HTTP 文档解析适配器。
     *
     * @param targetPolicy 公网目标策略
     * @param objectMapper JSON 编解码器
     */
    public MineruHttpDocumentParserAdapter(
            PublicHttpTargetPolicy targetPolicy,
            ObjectMapper objectMapper) {
        this.targetPolicy = targetPolicy;
        this.objectMapper = objectMapper;
    }

    /**
     * 返回 MinerU 解析器类型。
     *
     * @return MINERU
     */
    @Override
    public String parserType() {
        return "MINERU";
    }

    /**
     * 返回通用 HTTP 供应商编码。
     *
     * @return GENERIC_HTTP
     */
    @Override
    public String providerCode() {
        return "GENERIC_HTTP";
    }

    /**
     * 将原始文档发送到受限 HTTP 端点并读取稳定 JSON 结果。
     *
     * @param request 解析请求
     * @return 结构化文档
     */
    @Override
    public ParsedDocument parse(DocumentParseRequest request) {
        try {
            ExternalServiceRuntimeConfiguration configuration = request.configuration();
            if (configuration == null
                    || !"MINERU".equals(configuration.serviceType())
                    || !"GENERIC_HTTP".equals(configuration.providerCode())) {
                throw new IllegalArgumentException("invalid parser configuration");
            }
            Map<String, Object> config = configuration.config();
            int timeoutMillis = intSetting(
                    config,
                    "requestTimeoutMs",
                    DEFAULT_TIMEOUT_MILLIS,
                    500,
                    120_000);
            int maxFileBytes = intSetting(
                    config,
                    "maxFileBytes",
                    DEFAULT_MAX_FILE_BYTES,
                    1,
                    ABSOLUTE_MAX_FILE_BYTES);
            int maxResponseBytes = intSetting(
                    config,
                    "maxResponseBytes",
                    DEFAULT_MAX_RESPONSE_BYTES,
                    1,
                    ABSOLUTE_MAX_RESPONSE_BYTES);
            Set<String> allowedContentTypes = stringSet(
                    config,
                    "allowedContentTypes",
                    DEFAULT_CONTENT_TYPES);
            DocumentSource source = request.source();
            if (source.contentSize() <= 0
                    || source.contentSize() > maxFileBytes
                    || !allowedContentTypes.contains(source.contentType())) {
                throw new IllegalArgumentException("source rejected");
            }
            byte[] sourceBytes;
            try (InputStream inputStream = source.open()) {
                sourceBytes = readBounded(inputStream, maxFileBytes);
            }
            if (sourceBytes.length != source.contentSize()) {
                throw new IllegalArgumentException("source size mismatch");
            }
            URI target = resolveTarget(
                    configuration.baseUrl(),
                    stringSetting(config, "parsePath", "/parse"));
            targetPolicy.validate(target, Set.of(target.getHost()));
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(target)
                    .timeout(Duration.ofMillis(timeoutMillis))
                    .header("Accept", "application/json")
                    .header("Content-Type", source.contentType())
                    .header(
                            "X-File-Name-Base64",
                            Base64.getUrlEncoder()
                                    .withoutPadding()
                                    .encodeToString(source.fileName()
                                            .getBytes(StandardCharsets.UTF_8)))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(sourceBytes));
            if (configuration.credential() != null
                    && !configuration.credential().isBlank()) {
                requestBuilder.header(
                        "Authorization",
                        "Bearer " + configuration.credential());
            }
            byte[] responseBody;
            try (HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(timeoutMillis))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build()) {
                HttpResponse<InputStream> response = client.send(
                        requestBuilder.build(),
                        HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    closeQuietly(response.body());
                    throw new IOException("provider rejected request");
                }
                try (InputStream inputStream = response.body()) {
                    responseBody = readBounded(inputStream, maxResponseBytes);
                }
            }
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode contentNode = root == null ? null : root.get("content");
            if (contentNode == null
                    || !contentNode.isTextual()
                    || contentNode.asText().isBlank()) {
                throw new IOException("provider response missing content");
            }
            JsonNode formatNode = root.get("format");
            String format = formatNode != null && formatNode.isTextual()
                    ? formatNode.asText()
                    : "text";
            return "markdown".equalsIgnoreCase(format)
                    ? ParsedDocumentParser.markdown(contentNode.asText())
                    : ParsedDocumentParser.plainText(contentNode.asText());
        } catch (DocumentParsingException exception) {
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new DocumentParsingException(exception);
        } catch (IOException | RuntimeException exception) {
            throw new DocumentParsingException(exception);
        }
    }

    /**
     * 拼接基础地址和相对解析路径。
     *
     * @param baseUrl 基础地址
     * @param path 解析路径
     * @return 完整地址
     */
    private URI resolveTarget(String baseUrl, String path) {
        URI base = URI.create(baseUrl.endsWith("/") ? baseUrl : baseUrl + "/");
        URI relative = URI.create(path.startsWith("/") ? path.substring(1) : path);
        if (relative.isAbsolute() || relative.getHost() != null) {
            throw new IllegalArgumentException("parse path must be relative");
        }
        return base.resolve(relative);
    }

    /**
     * 读取不超过限制的请求或响应正文。
     *
     * @param inputStream 输入流
     * @param maxBytes 最大字节数
     * @return 有界字节
     * @throws IOException 读取失败
     */
    private byte[] readBounded(InputStream inputStream, int maxBytes)
            throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(
                Math.min(maxBytes, 8192));
        byte[] buffer = new byte[8192];
        int total = 0;
        int count;
        while ((count = inputStream.read(buffer)) >= 0) {
            total += count;
            if (total > maxBytes) {
                throw new IOException("body exceeds limit");
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    /**
     * 读取字符串设置。
     *
     * @param config 配置
     * @param key 设置名
     * @param fallback 默认值
     * @return 字符串设置
     */
    private String stringSetting(
            Map<String, Object> config,
            String key,
            String fallback) {
        Object value = config.get(key);
        return value instanceof String text && !text.isBlank() ? text : fallback;
    }

    /**
     * 读取受上下限保护的整数设置。
     *
     * @param config 配置
     * @param key 设置名
     * @param fallback 默认值
     * @param minimum 最小值
     * @param maximum 最大值
     * @return 整数设置
     */
    private int intSetting(
            Map<String, Object> config,
            String key,
            int fallback,
            int minimum,
            int maximum) {
        Object value = config.get(key);
        if (!(value instanceof Number number)) {
            return fallback;
        }
        int result = number.intValue();
        return Math.max(minimum, Math.min(maximum, result));
    }

    /**
     * 读取字符串集合设置。
     *
     * @param config 配置
     * @param key 设置名
     * @param fallback 默认值
     * @return 字符串集合
     */
    private Set<String> stringSet(
            Map<String, Object> config,
            String key,
            Set<String> fallback) {
        Object value = config.get(key);
        if (!(value instanceof List<?> values)) {
            return fallback;
        }
        java.util.LinkedHashSet<String> result = new java.util.LinkedHashSet<>();
        for (Object item : values) {
            if (item instanceof String text && !text.isBlank()) {
                result.add(text);
            }
        }
        return result.isEmpty() ? fallback : Set.copyOf(result);
    }

    /**
     * 尽力关闭供应商错误响应。
     *
     * @param inputStream 响应流
     */
    private void closeQuietly(InputStream inputStream) {
        try {
            inputStream.close();
        } catch (IOException ignored) {
            // HTTP 状态是主失败。
        }
    }
}
