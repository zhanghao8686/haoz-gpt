package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 对通用 HTTP 外部服务执行受限的能力自检。
 */
@Component
public class GenericHttpExternalServiceTester {

    private static final int DEFAULT_TIMEOUT_MILLIS = 5000;
    private static final int DEFAULT_MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int ABSOLUTE_MAX_RESPONSE_BYTES = 1024 * 1024;

    private final PublicHttpTargetPolicy targetPolicy;
    private final ObjectMapper objectMapper;

    /**
     * 创建通用 HTTP 外部服务自检器。
     *
     * @param targetPolicy 公网目标策略
     * @param objectMapper JSON 编解码器
     */
    public GenericHttpExternalServiceTester(
            PublicHttpTargetPolicy targetPolicy,
            ObjectMapper objectMapper) {
        this.targetPolicy = targetPolicy;
        this.objectMapper = objectMapper;
    }

    /**
     * 调用配置声明的自检地址并返回有界能力摘要。
     *
     * @param configuration 外部服务运行配置
     * @return 自检结果
     */
    public TestResult test(ExternalServiceRuntimeConfiguration configuration) {
        Map<String, Object> config = configuration.config();
        String testPath = stringSetting(config, "testPath", "/health");
        int timeoutMillis = intSetting(
                config,
                "requestTimeoutMs",
                DEFAULT_TIMEOUT_MILLIS,
                500,
                120_000);
        int maxResponseBytes = intSetting(
                config,
                "maxResponseBytes",
                DEFAULT_MAX_RESPONSE_BYTES,
                1,
                ABSOLUTE_MAX_RESPONSE_BYTES);
        URI target = resolveTarget(configuration.baseUrl(), testPath);
        targetPolicy.validate(target, Set.of(target.getHost()));
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(target)
                .timeout(Duration.ofMillis(timeoutMillis))
                .header("Accept", "application/json")
                .GET();
        if (configuration.credential() != null
                && !configuration.credential().isBlank()) {
            requestBuilder.header(
                    "Authorization",
                    "Bearer " + configuration.credential());
        }
        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(timeoutMillis))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()) {
            HttpResponse<InputStream> response = client.send(
                    requestBuilder.build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                closeQuietly(response.body());
                throw new ExternalServiceTestException("外部服务自检请求失败");
            }
            byte[] body;
            try (InputStream inputStream = response.body()) {
                body = readBounded(inputStream, maxResponseBytes);
            }
            JsonNode root = objectMapper.readTree(body);
            List<String> capabilities = new ArrayList<>();
            JsonNode capabilityNode = root == null ? null : root.get("capabilities");
            if (capabilityNode != null && capabilityNode.isArray()) {
                for (JsonNode item : capabilityNode) {
                    if (item.isTextual()
                            && !item.asText().isBlank()
                            && capabilities.size() < 20) {
                        capabilities.add(bounded(item.asText(), 64));
                    }
                }
            }
            JsonNode versionNode = root == null ? null : root.get("providerVersion");
            String providerVersion = versionNode != null && versionNode.isTextual()
                    ? bounded(versionNode.asText(), 64)
                    : null;
            return new TestResult(List.copyOf(capabilities), providerVersion);
        } catch (ExternalServiceTestException exception) {
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ExternalServiceTestException("外部服务自检被中断");
        } catch (IOException | RuntimeException exception) {
            throw new ExternalServiceTestException("外部服务暂时无法连接");
        }
    }

    /**
     * 拼接基础地址和仅允许相对路径的接口地址。
     *
     * @param baseUrl 基础地址
     * @param path 接口路径
     * @return 完整地址
     */
    private URI resolveTarget(String baseUrl, String path) {
        try {
            URI base = URI.create(baseUrl.endsWith("/") ? baseUrl : baseUrl + "/");
            URI relative = URI.create(path.startsWith("/") ? path.substring(1) : path);
            if (relative.isAbsolute() || relative.getHost() != null) {
                throw new IllegalArgumentException();
            }
            return base.resolve(relative);
        } catch (IllegalArgumentException exception) {
            throw new ExternalServiceTestException("外部服务自检地址无效");
        }
    }

    /**
     * 读取不超过限制的响应正文。
     *
     * @param inputStream 响应流
     * @param maxBytes 最大字节数
     * @return 响应字节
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
                throw new ExternalServiceTestException("外部服务响应超过大小限制");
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
        return value instanceof String text && !text.isBlank()
                ? text
                : fallback;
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
     * 限制公开摘要长度。
     *
     * @param value 原始值
     * @param maximum 最大字符数
     * @return 有界值
     */
    private String bounded(String value, int maximum) {
        return value.length() <= maximum ? value : value.substring(0, maximum);
    }

    /**
     * 尽力关闭不再读取的响应流。
     *
     * @param inputStream 响应流
     */
    private void closeQuietly(InputStream inputStream) {
        try {
            inputStream.close();
        } catch (IOException ignored) {
            // 原始 HTTP 状态是主失败。
        }
    }

    public record TestResult(
            List<String> capabilities,
            String providerVersion) {
    }

    public static class ExternalServiceTestException extends RuntimeException {

        /**
         * 创建不包含供应商原始响应的自检异常。
         *
         * @param message 稳定错误说明
         */
        public ExternalServiceTestException(String message) {
            super(message);
        }
    }
}
