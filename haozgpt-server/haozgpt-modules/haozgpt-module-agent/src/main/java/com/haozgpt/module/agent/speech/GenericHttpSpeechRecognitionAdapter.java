package com.haozgpt.module.agent.speech;

import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 实现通用、安全且可模拟的 HTTP ASR 契约。
 */
@Component
public class GenericHttpSpeechRecognitionAdapter
        implements SpeechRecognitionAdapter {

    private static final int DEFAULT_TIMEOUT_MILLIS = 30_000;
    private static final int DEFAULT_MAX_FILE_BYTES = 10 * 1024 * 1024;
    private static final int DEFAULT_MAX_RESPONSE_BYTES = 256 * 1024;
    private static final int ABSOLUTE_MAX_FILE_BYTES = 25 * 1024 * 1024;
    private static final int ABSOLUTE_MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final Set<String> DEFAULT_CONTENT_TYPES = Set.of(
            "audio/webm",
            "audio/wav",
            "audio/mpeg",
            "audio/mp4",
            "audio/ogg");

    private final PublicHttpTargetPolicy targetPolicy;
    private final ObjectMapper objectMapper;

    /**
     * 创建通用 HTTP ASR 适配器。
     *
     * @param targetPolicy 公网目标策略
     * @param objectMapper JSON 编解码器
     */
    public GenericHttpSpeechRecognitionAdapter(
            PublicHttpTargetPolicy targetPolicy,
            ObjectMapper objectMapper) {
        this.targetPolicy = targetPolicy;
        this.objectMapper = objectMapper;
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
     * 将音频发送到受限 HTTP 端点并读取稳定转写结果。
     *
     * @param request 识别请求
     * @return 识别结果
     */
    @Override
    public SpeechRecognitionResult recognize(SpeechRecognitionRequest request) {
        try {
            ExternalServiceRuntimeConfiguration configuration =
                    requireConfiguration(request.configuration());
            Map<String, Object> config = configuration.config();
            int timeoutMillis = SpeechHttpSupport.intSetting(
                    config,
                    "requestTimeoutMs",
                    DEFAULT_TIMEOUT_MILLIS,
                    500,
                    120_000);
            int maxFileBytes = SpeechHttpSupport.intSetting(
                    config,
                    "maxFileBytes",
                    DEFAULT_MAX_FILE_BYTES,
                    1,
                    ABSOLUTE_MAX_FILE_BYTES);
            int maxResponseBytes = SpeechHttpSupport.intSetting(
                    config,
                    "maxResponseBytes",
                    DEFAULT_MAX_RESPONSE_BYTES,
                    1,
                    ABSOLUTE_MAX_RESPONSE_BYTES);
            Set<String> allowedContentTypes = SpeechHttpSupport.stringSet(
                    config,
                    "allowedContentTypes",
                    DEFAULT_CONTENT_TYPES);
            String contentType =
                    SpeechHttpSupport.normalizeContentType(request.contentType());
            byte[] audio = request.audio();
            if (audio == null
                    || audio.length == 0
                    || audio.length > maxFileBytes
                    || !allowedContentTypes.contains(contentType)) {
                throw new IllegalArgumentException("audio rejected");
            }
            URI target = SpeechHttpSupport.resolveTarget(
                    configuration.baseUrl(),
                    SpeechHttpSupport.stringSetting(
                            config,
                            "recognizePath",
                            "/recognize"));
            targetPolicy.validate(target, Set.of(target.getHost()));
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(target)
                    .timeout(Duration.ofMillis(timeoutMillis))
                    .header("Accept", "application/json")
                    .header("Content-Type", contentType)
                    .header(
                            "X-File-Name-Base64",
                            Base64.getUrlEncoder()
                                    .withoutPadding()
                                    .encodeToString(requiredFileName(request.fileName())
                                            .getBytes(StandardCharsets.UTF_8)))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(audio));
            addCredential(requestBuilder, configuration.credential());
            byte[] responseBody;
            try (HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(timeoutMillis))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build()) {
                HttpResponse<InputStream> response = client.send(
                        requestBuilder.build(),
                        HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    SpeechHttpSupport.closeQuietly(response.body());
                    throw new IOException("provider rejected request");
                }
                try (InputStream inputStream = response.body()) {
                    responseBody = SpeechHttpSupport.readBounded(
                            inputStream,
                            maxResponseBytes);
                }
            }
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode transcriptNode = root == null ? null : root.get("transcript");
            if (transcriptNode == null
                    || !transcriptNode.isTextual()
                    || transcriptNode.asText().isBlank()) {
                throw new IOException("provider response missing transcript");
            }
            JsonNode durationNode = root.get("durationMs");
            Long durationMs = durationNode != null
                    && durationNode.isIntegralNumber()
                    && durationNode.asLong() >= 0
                    ? durationNode.asLong()
                    : null;
            return new SpeechRecognitionResult(
                    transcriptNode.asText().trim(),
                    durationMs);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new SpeechProcessingException("语音识别失败", exception);
        } catch (IOException | RuntimeException exception) {
            throw new SpeechProcessingException("语音识别失败", exception);
        }
    }

    /**
     * 校验运行配置属于当前 ASR 适配器。
     *
     * @param configuration 运行配置
     * @return 有效运行配置
     */
    private ExternalServiceRuntimeConfiguration requireConfiguration(
            ExternalServiceRuntimeConfiguration configuration) {
        if (configuration == null
                || !"ASR".equals(configuration.serviceType())
                || !"GENERIC_HTTP".equals(configuration.providerCode())
                || configuration.configSchemaVersion() != 1) {
            throw new IllegalArgumentException("invalid ASR configuration");
        }
        return configuration;
    }

    /**
     * 返回安全的非空文件名。
     *
     * @param fileName 原始文件名
     * @return 文件名
     */
    private String requiredFileName(String fileName) {
        return fileName == null || fileName.isBlank() ? "voice" : fileName;
    }

    /**
     * 在存在凭证时添加 Bearer 认证。
     *
     * @param requestBuilder HTTP 请求构建器
     * @param credential 服务凭证
     */
    private void addCredential(
            HttpRequest.Builder requestBuilder,
            String credential) {
        if (credential != null && !credential.isBlank()) {
            requestBuilder.header("Authorization", "Bearer " + credential);
        }
    }
}
