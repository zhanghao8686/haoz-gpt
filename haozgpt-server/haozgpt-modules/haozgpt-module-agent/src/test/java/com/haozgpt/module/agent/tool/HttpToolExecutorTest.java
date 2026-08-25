package com.haozgpt.module.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;

import com.haozgpt.module.agent.tool.HttpToolExecutor.HttpToolRuntimeConfiguration;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.web.error.HaozGptProblemException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class HttpToolExecutorTest {

    private HttpServer server;
    private String baseUrl;
    private AesGcmCredentialCipher credentialCipher;
    private HttpToolExecutor executor;

    /**
     * 启动只供当前测试使用的本地 HTTP 服务。
     */
    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        credentialCipher = AesGcmCredentialCipher.fromBase64(
                Base64.getEncoder().encodeToString(new byte[32]));
        HttpToolTargetPolicy targetPolicy = mock(HttpToolTargetPolicy.class);
        doNothing().when(targetPolicy).validate(any(), any());
        executor = new HttpToolExecutor(targetPolicy, credentialCipher, new ObjectMapper());
    }

    /**
     * 停止测试 HTTP 服务。
     */
    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    /**
     * 验证服务端凭证会注入请求，但不会出现在配置输出中。
     */
    @Test
    void injectsEncryptedServerCredential() {
        server.createContext("/credential", exchange -> {
            byte[] body = exchange.getRequestHeaders()
                    .getFirst("Authorization")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        HttpToolRuntimeConfiguration tool = tool(
                baseUrl + "/credential",
                1024,
                1024,
                "Authorization",
                credentialCipher.encrypt("Bearer server-secret"),
                null,
                1000);

        var result = executor.execute(tool, Map.of());

        assertThat(result.output().asString()).isEqualTo("Bearer server-secret");
    }

    /**
     * 验证 URL 参数会编码，而请求头和 JSON 正文不会被错误转换为 URL 编码。
     */
    @Test
    void rendersUrlSeparatelyFromHeadersAndJsonBody() {
        AtomicReference<String> rawQuery = new AtomicReference<>();
        AtomicReference<String> requestHeader = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        server.createContext("/render", exchange -> {
            rawQuery.set(exchange.getRequestURI().getRawQuery());
            requestHeader.set(exchange.getRequestHeaders().getFirst("X-Query"));
            requestBody.set(new String(
                    exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, 0);
            exchange.close();
        });
        HttpToolRuntimeConfiguration tool = new HttpToolRuntimeConfiguration(
                1L,
                "模板测试",
                "POST",
                baseUrl + "/render?query={{queryValue}}",
                Set.of("127.0.0.1"),
                Map.of("X-Query", "{{headerValue}}"),
                "{\"message\":\"{{bodyValue}}\"}",
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null);

        executor.execute(tool, Map.of(
                "queryValue", "中文 value",
                "headerValue", "plain value/a+b",
                "bodyValue", "中文 value"));

        assertThat(rawQuery.get()).isEqualTo("query=%E4%B8%AD%E6%96%87+value");
        assertThat(requestHeader.get()).isEqualTo("plain value/a+b");
        assertThat(requestBody.get()).isEqualTo("{\"message\":\"中文 value\"}");
    }

    /**
     * 验证客户端不会跟随重定向访问第二个地址。
     */
    @Test
    void rejectsRedirectWithoutFollowingTarget() {
        AtomicInteger redirectedRequests = new AtomicInteger();
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", baseUrl + "/private");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/private", exchange -> {
            redirectedRequests.incrementAndGet();
            exchange.sendResponseHeaders(200, 0);
            exchange.close();
        });

        assertThatThrownBy(() -> executor.execute(
                        tool(baseUrl + "/redirect", 1024, 1024, null, null, null, 1000),
                        Map.of()))
                .isInstanceOf(HttpToolResponseException.class)
                .satisfies(error -> {
                    HttpToolResponseException responseError =
                            (HttpToolResponseException) error;
                    assertThat(responseError.httpStatus()).isEqualTo(302);
                    assertThat(responseError.problem())
                            .isInstanceOf(HaozGptProblemException.class)
                            .hasMessageContaining("不允许重定向");
                });
        assertThat(redirectedRequests).hasValue(0);
    }

    /**
     * 验证非成功响应会保留真实 HTTP 状态，同时提供稳定工具错误。
     */
    @Test
    void preservesNonSuccessHttpStatusForAudit() {
        server.createContext("/unprocessable", exchange -> {
            exchange.sendResponseHeaders(422, -1);
            exchange.close();
        });

        assertThatThrownBy(() -> executor.execute(
                        tool(baseUrl + "/unprocessable", 1024, 1024, null, null, null, 1000),
                        Map.of()))
                .isInstanceOf(HttpToolResponseException.class)
                .satisfies(error -> {
                    HttpToolResponseException responseError =
                            (HttpToolResponseException) error;
                    assertThat(responseError.httpStatus()).isEqualTo(422);
                    assertThat(responseError.problem().type())
                            .isEqualTo("http-tool-execution-failed");
                    assertThat(responseError.problem().status().value()).isEqualTo(502);
                    assertThat(responseError.problem())
                            .hasMessageContaining("返回非成功状态");
                });
    }

    /**
     * 验证读取超时会返回稳定且不包含目标细节的错误。
     */
    @Test
    void rejectsTimedOutRequest() {
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(300);
                exchange.sendResponseHeaders(200, 0);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });

        assertThatThrownBy(() -> executor.execute(
                        tool(baseUrl + "/slow", 1024, 1024, null, null, null, 100),
                        Map.of()))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("HTTP 工具请求超时")
                .hasMessageNotContaining(baseUrl);
    }

    /**
     * 验证响应体超过限制时不会截断后伪装成功。
     */
    @Test
    void rejectsResponseBodyOverLimit() {
        server.createContext("/large", exchange -> {
            byte[] body = "response-too-large".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        assertThatThrownBy(() -> executor.execute(
                        tool(baseUrl + "/large", 8, 1024, null, null, null, 1000),
                        Map.of()))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("响应体超过");
    }

    /**
     * 验证响应提取后的节点输出仍受独立硬上限保护。
     */
    @Test
    void rejectsExtractedNodeOutputOverLimit() {
        server.createContext("/json", exchange -> {
            byte[] body = "{\"data\":\"long-output\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        assertThatThrownBy(() -> executor.execute(
                        tool(baseUrl + "/json", 1024, 4, null, null, "/data", 1000),
                        Map.of()))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("节点输出超过");
    }

    /**
     * 创建一份最小 HTTP 工具运行配置。
     *
     * @param url 目标地址
     * @param maxResponseBytes 响应体限制
     * @param maxOutputBytes 节点输出限制
     * @param credentialHeader 凭证请求头
     * @param encryptedCredential 加密凭证
     * @param responseJsonPointer 响应提取指针
     * @param readTimeoutMs 读取超时
     * @return HTTP 工具运行配置
     */
    private HttpToolRuntimeConfiguration tool(
            String url,
            int maxResponseBytes,
            int maxOutputBytes,
            String credentialHeader,
            String encryptedCredential,
            String responseJsonPointer,
            int readTimeoutMs) {
        return new HttpToolRuntimeConfiguration(
                1L,
                "测试工具",
                "GET",
                url,
                Set.of("127.0.0.1"),
                Map.of(),
                null,
                responseJsonPointer,
                1000,
                readTimeoutMs,
                maxResponseBytes,
                maxOutputBytes,
                credentialHeader,
                encryptedCredential);
    }
}
