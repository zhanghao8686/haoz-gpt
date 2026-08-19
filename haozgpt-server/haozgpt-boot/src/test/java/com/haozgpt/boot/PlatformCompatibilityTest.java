package com.haozgpt.boot;

import static org.assertj.core.api.Assertions.assertThat;

import cn.dev33.satoken.stp.StpUtil;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=false",
            "haozgpt.security.master-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
            "haozgpt.security.public-origin=http://localhost:5173",
            "haozgpt.system.admin.initialize=false",
            "haozgpt.storage.access-key=test-access-key",
            "haozgpt.storage.secret-key=test-secret-key"
        })
@Import(PlatformCompatibilityTest.CompatibilityController.class)
class PlatformCompatibilityTest {

    @LocalServerPort
    private int serverPort;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .build();

    /**
     * 验证 springdoc 能生成 OpenAPI JSON，Swagger UI 和 Knife4j 资源可以正常加载。
     */
    @Test
    void exposesOpenApiAndSwaggerUi() throws Exception {
        HttpResponse<String> apiDocsResponse = send("GET", "/v3/api-docs");
        HttpResponse<String> swaggerUiResponse = send("GET", "/swagger-ui.html");
        HttpResponse<String> knife4jResponse = send("GET", "/doc.html");

        assertThat(apiDocsResponse.statusCode()).isEqualTo(200);
        assertThat(apiDocsResponse.body()).contains("/compatibility/ping");
        assertThat(swaggerUiResponse.statusCode()).isEqualTo(200);
        assertThat(swaggerUiResponse.body()).containsIgnoringCase("swagger");
        assertThat(knife4jResponse.statusCode()).isEqualTo(200);
        assertThat(knife4jResponse.body()).containsIgnoringCase("knife4j");
    }

    /**
     * 验证 Sa-Token 在没有 Redis 依赖时可以完成登录、会话校验和退出。
     */
    @Test
    void supportsSaTokenWithoutRedis() throws Exception {
        HttpResponse<String> loginResponse = send("POST", "/compatibility/auth/login");

        assertThat(loginResponse.statusCode()).isEqualTo(200);
        assertThat(loginResponse.headers().allValues(HttpHeaders.SET_COOKIE))
                .anyMatch(cookie -> cookie.contains("HAOZGPT_SESSION="));
        assertThat(send("GET", "/compatibility/auth/session").body()).isEqualTo("true");

        assertThat(send("POST", "/compatibility/auth/logout").statusCode()).isEqualTo(200);
        assertThat(send("GET", "/compatibility/auth/session").body()).isEqualTo("false");
    }

    /**
     * 向随机端口的测试应用发送请求。
     *
     * @param method HTTP 方法
     * @param path 请求路径
     * @return HTTP 响应
     */
    private HttpResponse<String> send(String method, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + path))
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @RestController
    static class CompatibilityController {

        /**
         * 提供 springdoc 扫描所需的最小测试接口。
         *
         * @return 固定响应
         */
        @GetMapping(value = "/compatibility/ping", produces = MediaType.TEXT_PLAIN_VALUE)
        String ping() {
            return "pong";
        }

        /**
         * 创建测试登录会话并返回 Token。
         *
         * @return 新创建的 Token
         */
        @PostMapping(value = "/compatibility/auth/login", produces = MediaType.TEXT_PLAIN_VALUE)
        String login() {
            StpUtil.login(1L);
            return StpUtil.getTokenInfo().getTokenValue();
        }

        /**
         * 检查请求是否处于登录状态。
         *
         * @return 是否已登录
         */
        @GetMapping(value = "/compatibility/auth/session", produces = MediaType.TEXT_PLAIN_VALUE)
        String session() {
            return Boolean.toString(StpUtil.isLogin());
        }

        /**
         * 注销当前测试会话。
         */
        @PostMapping("/compatibility/auth/logout")
        void logout() {
            StpUtil.logout();
        }
    }
}
