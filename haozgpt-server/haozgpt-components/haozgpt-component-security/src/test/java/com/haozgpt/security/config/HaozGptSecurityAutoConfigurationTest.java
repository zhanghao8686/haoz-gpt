package com.haozgpt.security.config;

import static org.assertj.core.api.Assertions.assertThat;

import cn.dev33.satoken.stp.StpUtil;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
        classes = HaozGptSecurityAutoConfigurationTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "haozgpt.security.master-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
            "haozgpt.security.public-origin=http://localhost:5173"
        })
class HaozGptSecurityAutoConfigurationTest {

    private static final String PUBLIC_ORIGIN = "http://localhost:5173";

    @LocalServerPort
    private int serverPort;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .build();

    /**
     * 验证未登录调用管理接口会返回统一未认证错误。
     */
    @Test
    void rejectsUnauthenticatedAdminRequest() throws Exception {
        HttpResponse<String> response = send("GET", "/api/admin/v1/session", null);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body())
                .contains("\"type\":\"urn:haozgpt:problem:unauthenticated\"")
                .doesNotContain("NotLoginException");
    }

    /**
     * 验证登录端点可以匿名访问，登录后可以访问管理查询接口。
     */
    @Test
    void allowsLoginAndAuthenticatedReadRequest() throws Exception {
        assertThat(send("POST", "/api/admin/v1/auth/login", PUBLIC_ORIGIN).statusCode())
                .isEqualTo(200);

        HttpResponse<String> response = send("GET", "/api/admin/v1/session", null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("ok");
    }

    /**
     * 验证匿名登录请求也必须携带精确匹配的可信 Origin。
     */
    @Test
    void validatesOriginForAnonymousLoginRequest() throws Exception {
        assertThat(send("POST", "/api/admin/v1/auth/login", null).statusCode())
                .isEqualTo(403);
        assertThat(send("POST", "/api/admin/v1/auth/login", "http://localhost:5174")
                        .statusCode())
                .isEqualTo(403);
        assertThat(send("POST", "/api/admin/v1/auth/login", PUBLIC_ORIGIN).statusCode())
                .isEqualTo(200);
    }

    /**
     * 验证管理写请求必须携带精确匹配的 Origin。
     */
    @Test
    void validatesOriginForAuthenticatedWriteRequest() throws Exception {
        assertThat(send("POST", "/api/admin/v1/auth/login", PUBLIC_ORIGIN).statusCode())
                .isEqualTo(200);

        assertThat(send("POST", "/api/admin/v1/providers", null).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/api/admin/v1/providers", "http://localhost:5174")
                        .statusCode())
                .isEqualTo(403);
        assertThat(send("POST", "/api/admin/v1/providers", PUBLIC_ORIGIN)
                        .statusCode())
                .isEqualTo(200);
    }

    /**
     * 验证服务端主密钥缺失时安全自动配置会阻止应用启动。
     */
    @Test
    void failsStartupWithoutMasterKey() {
        new WebApplicationContextRunner()
                .withUserConfiguration(EmptyApplication.class)
                .withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations.of(
                        HaozGptSecurityAutoConfiguration.class))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasMessageContaining("服务端主密钥");
                });
    }

    /**
     * 验证有效主密钥会创建凭证加密器。
     */
    @Test
    void createsCredentialCipherFromValidMasterKey() {
        String masterKey =
                Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes());

        new WebApplicationContextRunner()
                .withUserConfiguration(EmptyApplication.class)
                .withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations.of(
                        HaozGptSecurityAutoConfiguration.class))
                .withPropertyValues(
                        "haozgpt.security.master-key=" + masterKey,
                        "haozgpt.security.public-origin=http://localhost:5173")
                .run(context ->
                        assertThat(context).hasSingleBean(AesGcmCredentialCipher.class));
    }

    /**
     * 向测试应用发送管理请求。
     *
     * @param method HTTP 方法
     * @param path 请求路径
     * @param origin 可选请求来源
     * @return HTTP 响应
     */
    private HttpResponse<String> send(String method, String path, String origin) throws Exception {
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (origin != null) {
            requestBuilder.header(HttpHeaders.ORIGIN, origin);
        }
        return httpClient.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(TestController.class)
    static class TestApplication {
    }

    @SpringBootConfiguration
    static class EmptyApplication {
    }

    @RestController
    static class TestController {

        /**
         * 创建测试管理员会话。
         */
        @PostMapping("/api/admin/v1/auth/login")
        void login() {
            StpUtil.login(1L);
        }

        /**
         * 返回受保护的管理查询结果。
         *
         * @return 固定响应
         */
        @GetMapping(value = "/api/admin/v1/session", produces = MediaType.TEXT_PLAIN_VALUE)
        String session() {
            return "ok";
        }

        /**
         * 接收受来源校验保护的管理写请求。
         */
        @PostMapping("/api/admin/v1/providers")
        void write() {
        }
    }
}
