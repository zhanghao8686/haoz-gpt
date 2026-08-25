package com.haozgpt.module.agent.speech;

import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 实现通用、安全且可模拟的 HTTP TTS 契约。
 */
@Component
public class GenericHttpSpeechSynthesisAdapter
        implements SpeechSynthesisAdapter {

    private static final int DEFAULT_TIMEOUT_MILLIS = 30_000;
    private static final int DEFAULT_MAX_TEXT_CHARACTERS = 20_000;
    private static final int DEFAULT_MAX_RESPONSE_BYTES = 10 * 1024 * 1024;
    private static final int ABSOLUTE_MAX_RESPONSE_BYTES = 25 * 1024 * 1024;
    private static final Set<String> DEFAULT_CONTENT_TYPES = Set.of(
            "audio/mpeg",
            "audio/wav",
            "audio/webm",
            "audio/mp4",
            "audio/ogg");

    private final PublicHttpTargetPolicy targetPolicy;
    private final ObjectMapper objectMapper;

    /**
     * 创建通用 HTTP TTS 适配器。
     *
     * @param targetPolicy 公网目标策略
     * @param objectMapper JSON 编解码器
     */
    public GenericHttpSpeechSynthesisAdapter(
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
     * 将最终回答发送到受限 HTTP 端点并读取音频正文。
     *
     * @param request 合成请求
     * @return 合成结果
     */
    @Override
    public SpeechSynthesisResult synthesize(SpeechSynthesisRequest request) {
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
            int maxTextCharacters = SpeechHttpSupport.intSetting(
                    config,
                    "maxTextCharacters",
                    DEFAULT_MAX_TEXT_CHARACTERS,
                    1,
                    20_000);
            int maxResponseBytes = SpeechHttpSupport.intSetting(
                    config,
                    "maxResponseBytes",
                    DEFAULT_MAX_RESPONSE_BYTES,
                    1,
                    ABSOLUTE_MAX_RESPONSE_BYTES);
            Set<String> allowedContentTypes = SpeechHttpSupport.stringSet(
                    config,
                    "allowedResponseContentTypes",
                    DEFAULT_CONTENT_TYPES);
            String text = request.text();
            if (text == null
                    || text.isBlank()
                    || text.length() > maxTextCharacters) {
                throw new IllegalArgumentException("text rejected");
            }
            URI target = SpeechHttpSupport.resolveTarget(
                    configuration.baseUrl(),
                    SpeechHttpSupport.stringSetting(
                            config,
                            "synthesizePath",
                            "/synthesize"));
            targetPolicy.validate(target, Set.of(target.getHost()));
            ObjectNode requestBody = objectMapper.createObjectNode()
                    .put("text", text);
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(target)
                    .timeout(Duration.ofMillis(timeoutMillis))
                    .header("Accept", String.join(", ", allowedContentTypes))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(
                            objectMapper.writeValueAsBytes(requestBody)));
            addCredential(requestBuilder, configuration.credential());
            byte[] responseBody;
            String contentType;
            Long durationMs;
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
                contentType = SpeechHttpSupport.normalizeContentType(
                        response.headers()
                                .firstValue("Content-Type")
                                .orElse(""));
                if (!allowedContentTypes.contains(contentType)) {
                    SpeechHttpSupport.closeQuietly(response.body());
                    throw new IOException("provider response content type rejected");
                }
                durationMs = parseDuration(
                        response.headers()
                                .allValues("X-Audio-Duration-Ms"));
                try (InputStream inputStream = response.body()) {
                    responseBody = SpeechHttpSupport.readBounded(
                            inputStream,
                            maxResponseBytes);
                }
            }
            if (responseBody.length == 0) {
                throw new IOException("provider response missing audio");
            }
            return new SpeechSynthesisResult(
                    responseBody,
                    contentType,
                    durationMs);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new SpeechProcessingException("语音合成失败", exception);
        } catch (IOException | RuntimeException exception) {
            throw new SpeechProcessingException("语音合成失败", exception);
        }
    }

    /**
     * 校验运行配置属于当前 TTS 适配器。
     *
     * @param configuration 运行配置
     * @return 有效运行配置
     */
    private ExternalServiceRuntimeConfiguration requireConfiguration(
            ExternalServiceRuntimeConfiguration configuration) {
        if (configuration == null
                || !"TTS".equals(configuration.serviceType())
                || !"GENERIC_HTTP".equals(configuration.providerCode())
                || configuration.configSchemaVersion() != 1) {
            throw new IllegalArgumentException("invalid TTS configuration");
        }
        return configuration;
    }

    /**
     * 解析可选的非负音频时长响应头。
     *
     * @param values 响应头值
     * @return 音频时长或空值
     */
    private Long parseDuration(List<String> values) {
        if (values.isEmpty()) {
            return null;
        }
        try {
            long durationMs = Long.parseLong(values.getFirst());
            return durationMs >= 0 ? durationMs : null;
        } catch (NumberFormatException exception) {
            return null;
        }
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
