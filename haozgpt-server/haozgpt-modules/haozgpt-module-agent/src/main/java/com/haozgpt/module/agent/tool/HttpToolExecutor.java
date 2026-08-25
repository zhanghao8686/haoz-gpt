package com.haozgpt.module.agent.tool;

import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.web.error.HaozGptProblemException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class HttpToolExecutor {

    private final HttpToolTargetPolicy targetPolicy;
    private final AesGcmCredentialCipher credentialCipher;
    private final ObjectMapper objectMapper;

    /**
     * 创建受控 HTTP 工具执行器。
     *
     * @param targetPolicy HTTP 目标安全策略
     * @param credentialCipher 凭证加密器
     * @param objectMapper JSON 编解码器
     */
    public HttpToolExecutor(
            HttpToolTargetPolicy targetPolicy,
            AesGcmCredentialCipher credentialCipher,
            ObjectMapper objectMapper) {
        this.targetPolicy = targetPolicy;
        this.credentialCipher = credentialCipher;
        this.objectMapper = objectMapper;
    }

    /**
     * 执行已保存的 HTTP 工具配置。
     *
     * @param tool 工具运行配置
     * @param parameters 调用参数
     * @return 受限节点输出
     */
    public HttpToolResult execute(
            HttpToolRuntimeConfiguration tool,
            Map<String, Object> parameters) {
        URI targetUri = URI.create(renderUrlTemplate(tool.urlTemplate(), parameters));
        targetPolicy.validate(targetUri, tool.allowedHosts());
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(tool.connectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpRequest request = buildRequest(tool, parameters, targetUri);
        try {
            HttpResponse<InputStream> response =
                    client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() >= 300 && response.statusCode() < 400) {
                closeQuietly(response.body());
                throw responseFailed(
                        response.statusCode(),
                        "HTTP 工具不允许重定向");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                closeQuietly(response.body());
                throw responseFailed(
                        response.statusCode(),
                        "HTTP 工具返回非成功状态");
            }
            byte[] responseBody = readLimited(response.body(), tool.maxResponseBytes());
            JsonNode output = extractOutput(
                    responseBody,
                    response.headers().firstValue("Content-Type").orElse(""),
                    tool.responseJsonPointer());
            if (output.toString().getBytes(StandardCharsets.UTF_8).length
                    > tool.maxOutputBytes()) {
                throw executionFailed("HTTP 工具节点输出超过限制");
            }
            return new HttpToolResult(response.statusCode(), output);
        } catch (java.net.http.HttpTimeoutException exception) {
            throw executionFailed("HTTP 工具请求超时");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw executionFailed("HTTP 工具请求被中断");
        } catch (IOException exception) {
            throw executionFailed("HTTP 工具请求失败");
        }
    }

    /**
     * 创建不自动重定向且带服务端凭证的 HTTP 请求。
     *
     * @param tool 工具运行配置
     * @param parameters 调用参数
     * @param targetUri 目标地址
     * @return HTTP 请求
     */
    private HttpRequest buildRequest(
            HttpToolRuntimeConfiguration tool,
            Map<String, Object> parameters,
            URI targetUri) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(targetUri)
                .timeout(Duration.ofMillis(tool.readTimeoutMs()));
        tool.requestHeaders().forEach(
                (name, value) -> builder.header(name, renderTextTemplate(value, parameters)));
        if (tool.encryptedCredential() != null) {
            builder.header(
                    tool.credentialHeader(),
                    credentialCipher.decrypt(tool.encryptedCredential()));
        }
        String body = tool.requestBodyTemplate() == null
                ? null
                : renderTextTemplate(tool.requestBodyTemplate(), parameters);
        HttpRequest.BodyPublisher bodyPublisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8);
        return builder.method(tool.method(), bodyPublisher).build();
    }

    /**
     * 按字节限制读取响应体，超限立即失败。
     *
     * @param inputStream 响应流
     * @param maxBytes 最大字节数
     * @return 完整响应字节
     * @throws IOException 响应读取失败
     */
    private byte[] readLimited(InputStream inputStream, int maxBytes) throws IOException {
        try (inputStream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw executionFailed("HTTP 工具响应体超过限制");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    /**
     * 按 JSON Pointer 提取响应；未配置时返回文本或完整 JSON。
     *
     * @param responseBody 响应字节
     * @param contentType 响应内容类型
     * @param responseJsonPointer JSON 提取指针
     * @return 节点输出
     */
    private JsonNode extractOutput(
            byte[] responseBody,
            String contentType,
            String responseJsonPointer) {
        String body = new String(responseBody, StandardCharsets.UTF_8);
        if (responseJsonPointer == null || responseJsonPointer.isBlank()) {
            if (contentType.toLowerCase().contains("json")) {
                try {
                    return objectMapper.readTree(body);
                } catch (JacksonException exception) {
                    throw executionFailed("HTTP 工具返回的 JSON 无效");
                }
            }
            return objectMapper.getNodeFactory().stringNode(body);
        }
        try {
            JsonNode extracted = objectMapper.readTree(body).at(responseJsonPointer);
            if (extracted.isMissingNode()) {
                throw executionFailed("HTTP 工具响应提取结果不存在");
            }
            return extracted.deepCopy();
        } catch (JacksonException | IllegalArgumentException exception) {
            throw executionFailed("HTTP 工具响应提取失败");
        }
    }

    /**
     * 渲染 URL 模板，并对参数值执行 URL 编码。
     *
     * @param template URL 模板
     * @param parameters 参数
     * @return 渲染后的 URL
     */
    private String renderUrlTemplate(String template, Map<String, Object> parameters) {
        String rendered = template;
        for (Map.Entry<String, Object> entry : parameters.entrySet()) {
            String text = String.valueOf(entry.getValue());
            rendered = rendered.replace(
                    "{{" + entry.getKey() + "}}",
                    URLEncoder.encode(text, StandardCharsets.UTF_8));
        }
        if (rendered.contains("{{") || rendered.contains("}}")) {
            throw executionFailed("HTTP 工具缺少模板参数");
        }
        return rendered;
    }

    /**
     * 渲染请求头或正文模板，保留参数原始文本。
     *
     * @param template 文本模板
     * @param parameters 参数
     * @return 渲染后的文本
     */
    private String renderTextTemplate(String template, Map<String, Object> parameters) {
        String rendered = template;
        for (Map.Entry<String, Object> entry : parameters.entrySet()) {
            rendered = rendered.replace(
                    "{{" + entry.getKey() + "}}",
                    String.valueOf(entry.getValue()));
        }
        if (rendered.contains("{{") || rendered.contains("}}")) {
            throw executionFailed("HTTP 工具缺少模板参数");
        }
        return rendered;
    }

    /**
     * 尽力关闭未读取的响应流。
     *
     * @param inputStream 响应流
     */
    private void closeQuietly(InputStream inputStream) {
        try {
            inputStream.close();
        } catch (IOException ignored) {
            // 响应已判定失败，此处不覆盖原始错误。
        }
    }

    /**
     * 创建稳定且不包含凭证或目标地址的工具错误。
     *
     * @param detail 错误说明
     * @return 工具执行错误
     */
    private HaozGptProblemException executionFailed(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_GATEWAY,
                "http-tool-execution-failed",
                "HTTP 工具执行失败",
                detail);
    }

    /**
     * 创建保留上游状态且沿用稳定 Problem 的响应错误。
     *
     * @param httpStatus 上游 HTTP 状态
     * @param detail 错误说明
     * @return HTTP 工具响应错误
     */
    private HttpToolResponseException responseFailed(
            int httpStatus,
            String detail) {
        return new HttpToolResponseException(
                httpStatus,
                executionFailed(detail));
    }

    public record HttpToolRuntimeConfiguration(
            long id,
            String name,
            String method,
            String urlTemplate,
            Set<String> allowedHosts,
            Map<String, String> requestHeaders,
            String requestBodyTemplate,
            String responseJsonPointer,
            int connectTimeoutMs,
            int readTimeoutMs,
            int maxResponseBytes,
            int maxOutputBytes,
            String credentialHeader,
            String encryptedCredential) {
    }

    public record HttpToolResult(int statusCode, JsonNode output) {
    }
}
