package com.haozgpt.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.haozgpt.web.config.HaozGptWebAutoConfiguration;
import com.haozgpt.web.error.HaozGptProblemException;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityScheme;
import jakarta.servlet.Filter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springdoc.core.models.GroupedOpenApi;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
        classes = HaozGptWebAutoConfigurationTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HaozGptWebAutoConfigurationTest {

    private static final String REQUEST_ID_HEADER = "X-Request-Id";
    private static final String REQUEST_ID_MDC_KEY = "requestId";

    @LocalServerPort
    private int serverPort;

    @Autowired
    private ApplicationContext applicationContext;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    /**
     * 验证合法请求 ID 会写回响应，并在控制器执行期间写入 MDC。
     */
    @Test
    void acceptsValidRequestIdAndExposesItThroughMdc() throws Exception {
        String requestId = "client-request_20260812";

        HttpResponse<String> response = send(
                "GET",
                "/api/public/v1/request-id",
                Map.of(REQUEST_ID_HEADER, requestId),
                null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue(REQUEST_ID_HEADER)).contains(requestId);
        assertThat(response.body()).isEqualTo(requestId);
    }

    /**
     * 验证非法请求 ID 会替换为 UUID，并在请求结束后清理 MDC。
     */
    @Test
    void replacesInvalidRequestIdWithUuidAndClearsMdc() throws Exception {
        Filter requestIdFilter = applicationContext.getBeansOfType(Filter.class).values().stream()
                .filter(filter -> filter.getClass().getName().startsWith("com.haozgpt.web"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未发现请求 ID Filter"));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/public/v1/request-id");
        MockHttpServletResponse response = new MockHttpServletResponse();
        request.addHeader(REQUEST_ID_HEADER, "invalid request id");
        MDC.remove(REQUEST_ID_MDC_KEY);

        requestIdFilter.doFilter(request, response, (servletRequest, servletResponse) -> {
            String generatedRequestId = MDC.get(REQUEST_ID_MDC_KEY);
            assertThat(UUID.fromString(generatedRequestId).toString()).isEqualTo(generatedRequestId);
        });

        String responseRequestId = response.getHeader(REQUEST_ID_HEADER);
        assertThat(UUID.fromString(responseRequestId).toString()).isEqualTo(responseRequestId);
        assertThat(MDC.get(REQUEST_ID_MDC_KEY)).isNull();
    }

    /**
     * 验证超过审计字段上限的请求 ID 会替换为 UUID。
     */
    @Test
    void replacesRequestIdLongerThanAuditColumnLimit() throws Exception {
        String oversizedRequestId = "a".repeat(65);

        HttpResponse<String> response = send(
                "GET",
                "/api/public/v1/request-id",
                Map.of(REQUEST_ID_HEADER, oversizedRequestId),
                null);

        String responseRequestId = response.headers().firstValue(REQUEST_ID_HEADER).orElseThrow();
        assertThat(UUID.fromString(responseRequestId).toString()).isEqualTo(responseRequestId);
        assertThat(response.body()).isEqualTo(responseRequestId);
    }

    /**
     * 验证 Bean Validation 失败会返回统一 Problem Details。
     */
    @Test
    void returnsProblemDetailsForBeanValidationFailure() throws Exception {
        String requestId = UUID.randomUUID().toString();

        HttpResponse<String> response = send(
                "POST",
                "/api/public/v1/validation",
                Map.of(
                        REQUEST_ID_HEADER, requestId,
                        HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE),
                "{\"name\":\"\"}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE))
                .hasValueSatisfying(value -> assertThat(value).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE));
        assertThat(response.body())
                .contains("\"type\":\"urn:haozgpt:problem:validation-failed\"")
                .contains("\"title\":\"请求参数校验失败\"")
                .contains("\"status\":400")
                .contains("\"detail\":")
                .contains("\"requestId\":\"" + requestId + "\"");
    }

    /**
     * 验证方法参数约束失败不会被误报为服务器内部错误。
     */
    @Test
    void returnsValidationProblemDetailsForConstraintViolation() throws Exception {
        String requestId = UUID.randomUUID().toString();

        HttpResponse<String> response = send(
                "GET",
                "/api/public/v1/number?value=0",
                Map.of(REQUEST_ID_HEADER, requestId),
                null);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE))
                .hasValueSatisfying(value -> assertThat(value).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE));
        assertThat(response.body())
                .contains("\"type\":\"urn:haozgpt:problem:validation-failed\"")
                .contains("\"title\":\"请求参数校验失败\"")
                .contains("\"status\":400")
                .contains("\"requestId\":\"" + requestId + "\"")
                .doesNotContain("internal-server-error")
                .doesNotContain("ConstraintViolationException");
    }

    /**
     * 验证 Spring MVC 原生方法校验也返回统一校验错误。
     */
    @Test
    void returnsValidationProblemDetailsForNativeMethodValidation() throws Exception {
        String requestId = UUID.randomUUID().toString();

        HttpResponse<String> response = send(
                "GET",
                "/api/public/v1/native-number?value=0",
                Map.of(REQUEST_ID_HEADER, requestId),
                null);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE))
                .hasValueSatisfying(value -> assertThat(value).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE));
        assertThat(response.body())
                .contains("\"type\":\"urn:haozgpt:problem:validation-failed\"")
                .contains("\"title\":\"请求参数校验失败\"")
                .contains("\"status\":400")
                .contains("\"requestId\":\"" + requestId + "\"")
                .doesNotContain("request-invalid")
                .doesNotContain("HandlerMethodValidationException");
    }

    /**
     * 验证未知异常会返回脱敏的统一 Problem Details。
     */
    @Test
    void returnsSanitizedProblemDetailsForUnknownException() throws Exception {
        String requestId = UUID.randomUUID().toString();

        HttpResponse<String> response = send(
                "GET",
                "/api/public/v1/failure",
                Map.of(REQUEST_ID_HEADER, requestId),
                null);

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE))
                .hasValueSatisfying(value -> assertThat(value).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE));
        assertThat(response.body())
                .contains("\"type\":\"urn:haozgpt:problem:internal-server-error\"")
                .contains("\"title\":\"服务器内部错误\"")
                .contains("\"status\":500")
                .contains("\"detail\":\"服务器处理请求时发生错误\"")
                .contains("\"requestId\":\"" + requestId + "\"")
                .doesNotContain("IllegalStateException")
                .doesNotContain("sensitive failure detail")
                .doesNotContain("HaozGptWebAutoConfigurationTest");
    }

    /**
     * 验证业务模块可以返回稳定且脱敏的 Problem Details。
     */
    @Test
    void returnsDeclaredProblemDetailsForBusinessFailure() throws Exception {
        String requestId = UUID.randomUUID().toString();

        HttpResponse<String> response = send(
                "GET",
                "/api/public/v1/business-failure",
                Map.of(REQUEST_ID_HEADER, requestId),
                null);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body())
                .contains("\"type\":\"urn:haozgpt:problem:invalid-credentials\"")
                .contains("\"title\":\"登录失败\"")
                .contains("\"detail\":\"用户名或密码错误\"")
                .contains("\"requestId\":\"" + requestId + "\"");
    }

    /**
     * 验证常见客户端请求错误不会被误报为服务器内部错误。
     */
    @Test
    void returnsProblemDetailsWithNativeStatusForClientErrors() throws Exception {
        HttpResponse<String> malformedJson = send(
                "POST",
                "/api/public/v1/validation",
                Map.of(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE),
                "{\"name\":");
        HttpResponse<String> invalidParameter =
                send("GET", "/api/public/v1/number?value=invalid", Map.of(), null);
        HttpResponse<String> unsupportedMethod =
                send("POST", "/api/public/v1/request-id", Map.of(), null);

        assertClientProblem(malformedJson, 400);
        assertClientProblem(invalidParameter, 400);
        assertClientProblem(unsupportedMethod, 405);
    }

    /**
     * 验证未知接口路径会返回统一的 404 Problem Details。
     */
    @Test
    void returnsProblemDetailsForUnknownApiPath() throws Exception {
        String requestId = UUID.randomUUID().toString();

        HttpResponse<String> response = send(
                "GET",
                "/api/public/v1/not-found",
                Map.of(REQUEST_ID_HEADER, requestId),
                null);

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE))
                .hasValueSatisfying(value -> assertThat(value).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE));
        assertThat(response.body())
                .contains("\"type\":\"urn:haozgpt:problem:resource-not-found\"")
                .contains("\"title\":\"请求资源不存在\"")
                .contains("\"status\":404")
                .contains("\"requestId\":\"" + requestId + "\"");
    }

    /**
     * 验证 OpenAPI 提供三个接口分组和两种认证方案。
     */
    @Test
    void exposesOpenApiGroupsAndSecuritySchemes() {
        Map<String, GroupedOpenApi> groups = applicationContext.getBeansOfType(GroupedOpenApi.class);
        Map<String, Object> pathsByGroup = groups.values().stream()
                .collect(Collectors.toMap(GroupedOpenApi::getGroup, GroupedOpenApi::getPathsToMatch));

        assertThat(pathsByGroup)
                .containsEntry("admin", java.util.List.of("/api/admin/v1/**"))
                .containsEntry("public", java.util.List.of("/api/public/v1/**"))
                .containsEntry("open-api", java.util.List.of("/api/open/v1/**"));

        OpenAPI openApi = applicationContext.getBean(OpenAPI.class);
        Map<String, SecurityScheme> securitySchemes = openApi.getComponents().getSecuritySchemes();
        assertThat(securitySchemes.get("adminSession"))
                .extracting(
                        SecurityScheme::getType,
                        SecurityScheme::getIn,
                        SecurityScheme::getName)
                .containsExactly(
                        SecurityScheme.Type.APIKEY,
                        SecurityScheme.In.COOKIE,
                        "HAOZGPT_SESSION");
        assertThat(securitySchemes.get("bearerToken"))
                .extracting(SecurityScheme::getType, SecurityScheme::getScheme)
                .containsExactly(SecurityScheme.Type.HTTP, "bearer");
    }

    /**
     * 验证三个分组 OpenAPI JSON 可通过实际 HTTP 路径访问。
     */
    @Test
    void servesGroupedOpenApiJson() throws Exception {
        HttpResponse<String> adminResponse =
                send("GET", "/v3/api-docs/admin", Map.of(), null);
        HttpResponse<String> publicResponse =
                send("GET", "/v3/api-docs/public", Map.of(), null);
        HttpResponse<String> openAgentResponse =
                send("GET", "/v3/api-docs/open-api", Map.of(), null);

        assertThat(adminResponse.statusCode()).isEqualTo(200);
        assertThat(adminResponse.body())
                .contains("/api/admin/v1/ping", "\"security\":[{\"adminSession\":[]}]");
        assertThat(publicResponse.statusCode()).isEqualTo(200);
        assertThat(publicResponse.body())
                .contains("/api/public/v1/request-id")
                .doesNotContain("\"security\":[");
        assertThat(openAgentResponse.statusCode()).isEqualTo(200);
        assertThat(openAgentResponse.body())
                .contains("/api/open/v1/ping", "\"security\":[{\"bearerToken\":[]}]");
    }

    /**
     * 验证生成 OpenAPI 文档不会出现 JSON Schema 克隆警告。
     */
    @Test
    void generatesOpenApiWithoutJsonSchemaWarnings() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(
                SpringDocUtils.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            HttpResponse<String> response =
                    send("GET", "/v3/api-docs/public", Map.of(), null);

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(appender.list)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .noneMatch(message -> message.contains(
                            "Json Processing Exception occurred"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /**
     * 验证组件自动配置已注册到 Spring Boot 的发现文件。
     */
    @Test
    void registersSpringBootAutoConfiguration() {
        assertThat(applicationContext.getBean(HaozGptWebAutoConfiguration.class)).isNotNull();
    }

    /**
     * 向测试应用发送 HTTP 请求。
     *
     * @param method HTTP 方法
     * @param path 请求路径
     * @param headers 请求头
     * @param body 可选请求体
     * @return HTTP 响应
     */
    private HttpResponse<String> send(
            String method,
            String path,
            Map<String, String> headers,
            String body) throws Exception {
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + path));
        headers.forEach(requestBuilder::header);
        HttpRequest.BodyPublisher bodyPublisher =
                body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body);
        return httpClient.send(
                requestBuilder.method(method, bodyPublisher).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 验证客户端错误响应使用稳定且脱敏的 Problem Details。
     *
     * @param response HTTP 响应
     * @param expectedStatus 预期状态码
     */
    private void assertClientProblem(HttpResponse<String> response, int expectedStatus) {
        assertThat(response.statusCode()).isEqualTo(expectedStatus);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE))
                .hasValueSatisfying(value -> assertThat(value).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE));
        assertThat(response.body())
                .contains("\"type\":\"urn:haozgpt:problem:request-invalid\"")
                .contains("\"status\":" + expectedStatus)
                .contains("\"requestId\":")
                .doesNotContain("internal-server-error")
                .doesNotContain("HttpMessageNotReadableException")
                .doesNotContain("MethodArgumentTypeMismatchException")
                .doesNotContain("HttpRequestMethodNotSupportedException");
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({TestController.class, NativeValidationController.class})
    static class TestApplication {
    }

    @Validated
    @RestController
    static class TestController {

        /**
         * 返回请求处理期间 MDC 中的请求 ID。
         *
         * @return 当前请求 ID
         */
        @GetMapping(value = "/api/public/v1/request-id", produces = MediaType.TEXT_PLAIN_VALUE)
        String requestId() {
            return MDC.get(REQUEST_ID_MDC_KEY);
        }

        /**
         * 提供管理分组 OpenAPI 的最小测试接口。
         *
         * @return 固定响应
         */
        @GetMapping(value = "/api/admin/v1/ping", produces = MediaType.TEXT_PLAIN_VALUE)
        String adminPing() {
            return "pong";
        }

        /**
         * 提供开放 Agent 分组 OpenAPI 的最小测试接口。
         *
         * @return 固定响应
         */
        @GetMapping(value = "/api/open/v1/ping", produces = MediaType.TEXT_PLAIN_VALUE)
        String openAgentPing() {
            return "pong";
        }

        /**
         * 接收需要 Bean Validation 校验的请求。
         *
         * @param request 测试请求
         * @return 已校验的名称
         */
        @PostMapping(value = "/api/public/v1/validation", produces = MediaType.TEXT_PLAIN_VALUE)
        String validate(@Valid @RequestBody ValidationRequest request) {
            return request.name();
        }

        /**
         * 接收需要转换为整数的请求参数。
         *
         * @param value 整数参数
         * @return 参数值
         */
        @GetMapping(value = "/api/public/v1/number", produces = MediaType.TEXT_PLAIN_VALUE)
        int number(@RequestParam("value") @Min(1) int value) {
            return value;
        }

        /**
         * 抛出包含敏感细节的未知异常。
         */
        @GetMapping("/api/public/v1/failure")
        void fail() {
            throw new IllegalStateException("sensitive failure detail");
        }

        /**
         * 抛出业务模块声明的稳定错误。
         */
        @GetMapping("/api/public/v1/business-failure")
        void businessFailure() {
            throw new HaozGptProblemException(
                    HttpStatus.UNAUTHORIZED,
                    "invalid-credentials",
                    "登录失败",
                    "用户名或密码错误");
        }
    }

    @RestController
    static class NativeValidationController {

        /**
         * 使用 Spring MVC 原生方法校验接收整数参数。
         *
         * @param value 整数参数
         * @return 参数值
         */
        @GetMapping(value = "/api/public/v1/native-number", produces = MediaType.TEXT_PLAIN_VALUE)
        int nativeNumber(@RequestParam("value") @Min(1) int value) {
            return value;
        }
    }

    record ValidationRequest(@NotBlank String name) {
    }
}
