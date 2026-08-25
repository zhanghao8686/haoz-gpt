package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.verify;

import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.json.JsonMapper;

class GenericHttpExternalServiceTesterTest {

    private HttpServer server;
    private PublicHttpTargetPolicy targetPolicy;
    private GenericHttpExternalServiceTester tester;

    /**
     * 创建本地模拟服务和受控 SSRF 策略。
     *
     * @throws Exception 模拟服务启动失败
     */
    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        targetPolicy = Mockito.mock(PublicHttpTargetPolicy.class);
        tester = new GenericHttpExternalServiceTester(
                targetPolicy,
                JsonMapper.builder().build());
    }

    /**
     * 停止本地模拟服务。
     */
    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    /**
     * 验证自检只返回稳定能力摘要，并在请求前执行 SSRF 校验。
     */
    @Test
    void returnsBoundedCapabilitySummaryAfterTargetValidation() {
        server.createContext("/health", exchange -> {
            byte[] response = """
                    {"capabilities":["parse","layout"],"providerVersion":"mock-v1",
                     "credential":"must-not-leak"}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        var result = tester.test(configuration(Map.of(
                "testPath", "/health",
                "requestTimeoutMs", 2000,
                "maxResponseBytes", 1024)));

        assertThat(result.capabilities()).containsExactly("parse", "layout");
        assertThat(result.providerVersion()).isEqualTo("mock-v1");
        assertThat(result.toString()).doesNotContain("must-not-leak");
        verify(targetPolicy).validate(any(), anySet());
    }

    /**
     * 验证超限响应被拒绝，供应商正文不会进入稳定错误。
     */
    @Test
    void rejectsOversizedResponseWithoutLeakingProviderBody() {
        String providerBody = "sensitive-provider-response".repeat(20);
        server.createContext("/health", exchange -> {
            byte[] response = providerBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        assertThatThrownBy(() -> tester.test(configuration(Map.of(
                        "testPath", "/health",
                        "requestTimeoutMs", 2000,
                        "maxResponseBytes", 64))))
                .isInstanceOfSatisfying(
                        GenericHttpExternalServiceTester.ExternalServiceTestException.class,
                        exception -> assertThat(exception.getMessage())
                                .isEqualTo("外部服务响应超过大小限制")
                                .doesNotContain(providerBody));
    }

    /**
     * 创建指向本地模拟服务的运行配置。
     *
     * @param config 非敏感设置
     * @return 外部服务运行配置
     */
    private ExternalServiceRuntimeConfiguration configuration(Map<String, Object> config) {
        return new ExternalServiceRuntimeConfiguration(
                41L,
                "MINERU",
                "GENERIC_HTTP",
                "http://127.0.0.1:" + server.getAddress().getPort(),
                1,
                config,
                "secret-token");
    }
}
