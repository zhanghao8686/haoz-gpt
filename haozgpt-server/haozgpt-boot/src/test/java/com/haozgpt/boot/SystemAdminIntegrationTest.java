package com.haozgpt.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.stream.StreamSupport;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SystemAdminIntegrationTest {

    private static final String PGVECTOR_IMAGE = "pgvector/pgvector:0.8.6-pg17";
    private static final String PUBLIC_ORIGIN = "http://localhost:5173";
    private static final String ADMIN_USERNAME = "admin";
    private static final String ADMIN_PASSWORD = "Strong-password-2026";
    private static final String API_KEY = "sk-integration-secret";
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));
    private static HttpServer modelServer;

    static {
        POSTGRES.start();
    }

    @LocalServerPort
    private int serverPort;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .build();

    /**
     * 启动用于连接测试的本地 OpenAI-compatible 服务。
     */
    @BeforeAll
    static void startModelServer() throws IOException {
        modelServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        modelServer.createContext("/chat/completions", exchange -> respond(
                exchange,
                """
                {"choices":[{"message":{"content":"pong"}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}
                """));
        modelServer.createContext("/embeddings", exchange -> respond(
                exchange,
                """
                {"data":[{"index":0,"embedding":[0.1,0.2,0.3]}]}
                """));
        modelServer.start();
    }

    /**
     * 停止本地模型服务。
     */
    @AfterAll
    static void stopModelServer() {
        if (modelServer != null) {
            modelServer.stop(0);
        }
    }

    /**
     * 注入数据库、安全参数和管理员初始化信息。
     *
     * @param registry 动态配置注册器
     */
    @DynamicPropertySource
    static void configureApplication(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add(
                "haozgpt.security.master-key",
                () -> "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        registry.add("haozgpt.security.public-origin", () -> PUBLIC_ORIGIN);
        registry.add("haozgpt.system.admin.username", () -> ADMIN_USERNAME);
        registry.add("haozgpt.system.admin.password", () -> ADMIN_PASSWORD);
        registry.add("haozgpt.storage.access-key", () -> "test-access-key");
        registry.add("haozgpt.storage.secret-key", () -> "test-secret-key");
    }

    /**
     * 验证管理员会话、密钥加密、模型配置和连接测试完整闭环。
     */
    @Test
    void completesAdminSessionAndModelConfigurationFlow() throws Exception {
        assertInitializedAdministrator();

        HttpResponse<String> unauthenticatedSession =
                send("GET", "/api/admin/v1/auth/session", null, null);
        assertThat(unauthenticatedSession.statusCode()).isEqualTo(401);

        HttpResponse<String> invalidLogin = send(
                "POST",
                "/api/admin/v1/auth/login",
                """
                {"username":"admin","password":"wrong-password"}
                """,
                PUBLIC_ORIGIN);
        assertThat(invalidLogin.statusCode()).isEqualTo(401);
        assertThat(invalidLogin.body())
                .contains("\"type\":\"urn:haozgpt:problem:invalid-credentials\"")
                .doesNotContain("wrong-password");

        HttpResponse<String> login = send(
                "POST",
                "/api/admin/v1/auth/login",
                """
                {"username":"admin","password":"Strong-password-2026"}
                """,
                PUBLIC_ORIGIN);
        assertThat(login.statusCode()).isEqualTo(200);
        assertThat(login.body()).contains("\"authenticated\":true", "\"username\":\"admin\"");
        assertThat(login.headers().allValues(HttpHeaders.SET_COOKIE))
                .anyMatch(cookie -> cookie.contains("HAOZGPT_SESSION=")
                        && cookie.contains("HttpOnly")
                        && cookie.contains("SameSite=Lax"));

        assertThat(send("GET", "/api/admin/v1/auth/session", null, null).statusCode())
                .isEqualTo(200);
        HttpResponse<String> profile =
                send("GET", "/api/admin/v1/account/profile", null, null);
        assertThat(profile.statusCode()).isEqualTo(200);
        assertThat(profile.body())
                .contains("\"username\":\"admin\"")
                .contains("\"displayName\":\"admin\"")
                .contains("\"status\":\"ENABLED\"")
                .contains("\"createdAt\":")
                .contains("\"lastLoginAt\":");

        HttpResponse<String> updatedProfile = send(
                "PUT",
                "/api/admin/v1/account/profile",
                """
                {"displayName":"张浩"}
                """,
                PUBLIC_ORIGIN);
        assertThat(updatedProfile.statusCode()).isEqualTo(200);
        assertThat(updatedProfile.body()).contains("\"displayName\":\"张浩\"");
        assertThat(send("GET", "/api/admin/v1/auth/session", null, null).body())
                .contains("\"displayName\":\"张浩\"");
        assertThat(send(
                        "PUT",
                        "/api/admin/v1/account/profile",
                        """
                        {"displayName":" "}
                        """,
                        PUBLIC_ORIGIN)
                        .statusCode())
                .isEqualTo(400);

        HttpResponse<String> missingOrigin = send(
                "POST",
                "/api/admin/v1/model-providers",
                providerRequest(),
                null);
        assertThat(missingOrigin.statusCode()).isEqualTo(403);

        HttpResponse<String> providerResponse = send(
                "POST",
                "/api/admin/v1/model-providers",
                providerRequest(),
                PUBLIC_ORIGIN);
        assertThat(providerResponse.statusCode()).isEqualTo(201);
        assertThat(providerResponse.body())
                .contains("\"providerType\":\"OPENAI_COMPATIBLE\"")
                .contains("\"apiKeyConfigured\":true")
                .doesNotContain(API_KEY);
        long providerId = jsonLong(providerResponse.body(), "id");
        assertEncryptedApiKey(providerId);
        assertProviderAuditLog(providerId);

        HttpResponse<String> updatedProviderResponse = send(
                "PUT",
                "/api/admin/v1/model-providers/" + providerId,
                providerRequest("本地兼容服务更新", ""),
                PUBLIC_ORIGIN);
        assertThat(updatedProviderResponse.statusCode()).isEqualTo(200);
        assertThat(updatedProviderResponse.body())
                .contains("\"name\":\"本地兼容服务更新\"")
                .doesNotContain(API_KEY);
        assertProviderUpdateAuditLog(providerId);

        HttpResponse<String> chatModelResponse = send(
                "POST",
                "/api/admin/v1/model-providers/" + providerId + "/models",
                """
                {
                  "name":"默认对话模型",
                  "capability":"CHAT",
                  "modelName":"chat-test",
                  "status":"ENABLED"
                }
                """,
                PUBLIC_ORIGIN);
        assertThat(chatModelResponse.statusCode()).isEqualTo(201);
        long chatModelId = jsonLong(chatModelResponse.body(), "id");

        HttpResponse<String> chatTestResponse = send(
                "POST",
                "/api/admin/v1/model-configs/" + chatModelId + "/test",
                null,
                PUBLIC_ORIGIN);
        assertThat(chatTestResponse.statusCode()).isEqualTo(200);
        assertThat(chatTestResponse.body()).contains("\"success\":true");

        HttpResponse<String> embeddingModelResponse = send(
                "POST",
                "/api/admin/v1/model-providers/" + providerId + "/models",
                """
                {
                  "name":"默认向量模型",
                  "capability":"EMBEDDING",
                  "modelName":"embedding-test",
                  "embeddingDimension":1024,
                  "status":"ENABLED"
                }
                """,
                PUBLIC_ORIGIN);
        long embeddingModelId = jsonLong(embeddingModelResponse.body(), "id");
        HttpResponse<String> embeddingTestResponse = send(
                "POST",
                "/api/admin/v1/model-configs/" + embeddingModelId + "/test",
                null,
                PUBLIC_ORIGIN);
        assertThat(embeddingTestResponse.statusCode()).isEqualTo(422);
        assertThat(embeddingTestResponse.body())
                .contains("\"type\":\"urn:haozgpt:problem:model-unavailable\"")
                .contains("1024", "3")
                .doesNotContain(API_KEY);

        HttpResponse<String> providers =
                send("GET", "/api/admin/v1/model-providers", null, null);
        assertThat(providers.statusCode()).isEqualTo(200);
        assertThat(providers.body())
                .contains("默认对话模型", "默认向量模型", "\"apiKeyConfigured\":true")
                .doesNotContain(API_KEY)
                .doesNotContain("encryptedApiKey");

        assertThat(send("POST", "/api/admin/v1/auth/logout", null, PUBLIC_ORIGIN)
                        .statusCode())
                .isEqualTo(204);
        assertThat(send("GET", "/api/admin/v1/auth/session", null, null).statusCode())
                .isEqualTo(401);
    }

    /**
     * 验证管理 OpenAPI 对登录接口声明匿名，并保留其他管理接口的会话认证。
     */
    @Test
    void documentsAdminAuthenticationBoundaryWithoutCredentials() throws Exception {
        HttpResponse<String> response = send("GET", "/v3/api-docs/admin", null, null);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode openApi = objectMapper.readTree(response.body());
        JsonNode loginSecurity = openApi
                .path("paths")
                .path("/api/admin/v1/auth/login")
                .path("post")
                .path("security");
        assertThat(loginSecurity.isArray()).isTrue();
        assertThat(loginSecurity.isEmpty()).isTrue();
        assertThat(openApi.path("security").path(0).path("adminSession").isArray()).isTrue();
        assertThat(openApi
                        .path("paths")
                        .path("/api/admin/v1/model-providers")
                        .path("get")
                        .has("security"))
                .isFalse();
        JsonNode accountPaths = openApi.path("paths");
        assertThat(accountPaths.has("/api/admin/v1/account/profile")).isTrue();
        assertThat(accountPaths
                        .path("/api/admin/v1/account/profile")
                        .has("get"))
                .isTrue();
        assertThat(accountPaths
                        .path("/api/admin/v1/account/profile")
                        .has("put"))
                .isTrue();
        JsonNode usageOperation = accountPaths
                .path("/api/admin/v1/account/usage")
                .path("get");
        assertThat(usageOperation.isMissingNode()).isFalse();
        assertUsageParameter(usageOperation, "range", "30D", null, null);
        assertUsageParameter(usageOperation, "page", "1", 1, null);
        assertUsageParameter(usageOperation, "size", "20", 1, 100);
        assertThat(response.body())
                .doesNotContain(API_KEY)
                .doesNotContain(ADMIN_PASSWORD);
    }

    /**
     * 验证使用记录 OpenAPI 参数及分页边界。
     *
     * @param operation 使用记录 OpenAPI 操作
     * @param name 参数名称
     * @param defaultValue 默认值
     * @param minimum 最小值
     * @param maximum 最大值
     */
    private void assertUsageParameter(
            JsonNode operation,
            String name,
            String defaultValue,
            Integer minimum,
            Integer maximum) {
        JsonNode parameter = StreamSupport.stream(
                        operation.path("parameters").spliterator(),
                        false)
                .filter(candidate -> name.equals(candidate.path("name").asString()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("缺少使用记录参数: " + name));
        JsonNode schema = parameter.path("schema");

        assertThat(parameter.path("in").asString()).isEqualTo("query");
        assertThat(schema.path("default").asText()).isEqualTo(defaultValue);
        if (minimum != null) {
            assertThat(schema.path("minimum").asInt()).isEqualTo(minimum);
        }
        if (maximum != null) {
            assertThat(schema.path("maximum").asInt()).isEqualTo(maximum);
        }
    }

    /**
     * 生成供应商创建请求。
     *
     * @return JSON 请求体
     */
    private String providerRequest() {
        return providerRequest("本地兼容服务", API_KEY);
    }

    /**
     * 生成可指定名称和密钥的供应商请求。
     *
     * @param name 供应商名称
     * @param apiKey API Key，更新时可留空
     * @return JSON 请求体
     */
    private String providerRequest(String name, String apiKey) {
        return """
                {
                  "name":"%s",
                  "providerType":"OPENAI_COMPATIBLE",
                  "baseUrl":"http://127.0.0.1:%d",
                  "apiKey":"%s",
                  "extensionConfig":{}
                }
                """
                .formatted(name, modelServer.getAddress().getPort(), apiKey);
    }

    /**
     * 验证首次启动只创建一个管理员且密码未以明文保存。
     */
    private void assertInitializedAdministrator() throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "SELECT username, password_hash FROM sys_user")) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString("username")).isEqualTo(ADMIN_USERNAME);
            assertThat(resultSet.getString("password_hash"))
                    .startsWith("pbkdf2-sha256$")
                    .doesNotContain(ADMIN_PASSWORD);
            assertThat(resultSet.next()).isFalse();
        }
    }

    /**
     * 验证数据库只保存加密后的 API Key。
     *
     * @param providerId 供应商主键
     */
    private void assertEncryptedApiKey(long providerId) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "SELECT encrypted_api_key FROM sys_ai_provider WHERE id = " + providerId)) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1)).startsWith("v1:").doesNotContain(API_KEY);
        }
    }

    /**
     * 验证供应商凭证操作写入脱敏审计日志。
     *
     * @param providerId 供应商主键
     */
    private void assertProviderAuditLog(long providerId) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        """
                        SELECT operator_user_id, operation, target_type, target_id,
                               result, request_id, detail::text
                        FROM sys_audit_log
                        WHERE operation = 'MODEL_PROVIDER_CREATE'
                          AND target_id = '%d'
                        """
                                .formatted(providerId))) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getLong("operator_user_id")).isPositive();
            assertThat(resultSet.getString("target_type")).isEqualTo("MODEL_PROVIDER");
            assertThat(resultSet.getString("result")).isEqualTo("SUCCESS");
            assertThat(resultSet.getString("request_id")).isNotBlank();
            assertThat(resultSet.getString("detail"))
                    .contains("本地兼容服务")
                    .doesNotContain(API_KEY, "apiKey", "encryptedApiKey");
            assertThat(resultSet.next()).isFalse();
        }
    }

    /**
     * 验证供应商更新操作写入脱敏审计日志。
     *
     * @param providerId 供应商主键
     */
    private void assertProviderUpdateAuditLog(long providerId) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        """
                        SELECT detail::text
                        FROM sys_audit_log
                        WHERE operation = 'MODEL_PROVIDER_UPDATE'
                          AND target_id = '%d'
                        """
                                .formatted(providerId))) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString("detail"))
                    .contains("本地兼容服务更新")
                    .doesNotContain(API_KEY, "apiKey", "encryptedApiKey");
            assertThat(resultSet.next()).isFalse();
        }
    }

    /**
     * 发送带 Cookie 的管理 HTTP 请求。
     *
     * @param method HTTP 方法
     * @param path 请求路径
     * @param body 可选 JSON 请求体
     * @param origin 可选请求来源
     * @return HTTP 响应
     */
    private HttpResponse<String> send(String method, String path, String body, String origin)
            throws Exception {
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + path));
        if (body != null) {
            requestBuilder.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        }
        if (origin != null) {
            requestBuilder.header(HttpHeaders.ORIGIN, origin);
        }
        HttpRequest.BodyPublisher publisher =
                body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body);
        return httpClient.send(
                requestBuilder.method(method, publisher).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 从简单 JSON 响应中读取数值字段。
     *
     * @param json JSON 文本
     * @param fieldName 字段名
     * @return 数值
     */
    private long jsonLong(String json, String fieldName) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\"" + fieldName + "\"\\s*:\\s*(\\d+)")
                .matcher(json);
        assertThat(matcher.find()).as(json).isTrue();
        return Long.parseLong(matcher.group(1));
    }

    /**
     * 返回固定 JSON 模型响应。
     *
     * @param exchange HTTP 交换
     * @param responseBody JSON 响应体
     */
    private static void respond(HttpExchange exchange, String responseBody) throws IOException {
        assertThat(exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION))
                .isEqualTo("Bearer " + API_KEY);
        exchange.getRequestBody().readAllBytes();
        byte[] responseBytes = responseBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(200, responseBytes.length);
        exchange.getResponseBody().write(responseBytes);
        exchange.close();
    }
}
