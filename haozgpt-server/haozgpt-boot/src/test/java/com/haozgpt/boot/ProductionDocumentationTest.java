package com.haozgpt.boot;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

@ActiveProfiles("prod")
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
class ProductionDocumentationTest {

    @LocalServerPort
    private int serverPort;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    /**
     * 验证生产环境默认关闭 OpenAPI、Swagger UI 和 Knife4j。
     */
    @Test
    void disablesDocumentationEndpointsByDefault() throws Exception {
        assertThat(statusOf("/v3/api-docs")).isEqualTo(404);
        assertThat(statusOf("/swagger-ui.html")).isEqualTo(404);
        assertThat(statusOf("/doc.html")).isEqualTo(404);
    }

    /**
     * 请求指定路径并返回 HTTP 状态码。
     *
     * @param path 请求路径
     * @return HTTP 状态码
     */
    private int statusOf(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + path))
                .GET()
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
