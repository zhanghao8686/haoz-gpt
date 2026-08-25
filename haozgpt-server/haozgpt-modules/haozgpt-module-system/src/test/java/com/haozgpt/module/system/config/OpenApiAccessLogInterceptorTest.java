package com.haozgpt.module.system.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.service.OpenApiAccessLogService;
import com.haozgpt.module.system.service.OpenApiAccessLogService.OpenApiAccessCommand;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

class OpenApiAccessLogInterceptorTest {

    /**
     * 验证开放请求完成后记录认证、路径、状态、耗时和稳定错误。
     */
    @Test
    void recordsCompletedOpenApiRequest() {
        OpenApiAccessLogService service =
                org.mockito.Mockito.mock(
                        OpenApiAccessLogService.class);
        long[] values = {1_000_000_000L, 1_023_000_000L};
        AtomicInteger index = new AtomicInteger();
        LongSupplier nanoTime =
                () -> values[index.getAndIncrement()];
        OpenApiAccessLogInterceptor interceptor =
                new OpenApiAccessLogInterceptor(
                        service,
                        nanoTime);
        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST",
                "/api/open/v1/agents/3/conversations");
        request.addHeader("X-Trace-Id", "trace-1");
        request.addHeader("Idempotency-Key", "idem-1");
        request.setAttribute(
                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,
                "/api/open/v1/agents/{agentId}/conversations");
        request.setAttribute(
                OpenApiAuthorizationApi.REQUEST_CONTEXT_ATTRIBUTE,
                new OpenApiRequestContext(
                        7L,
                        "hzg_prefix",
                        Set.of(OpenApiScope.AGENT_CHAT),
                        Set.of(3L),
                        Set.of(),
                        null));
        request.setAttribute(
                HaozGptProblemDetailsHandler
                        .ERROR_TYPE_REQUEST_ATTRIBUTE,
                "open-api-scope-denied");
        request.setAttribute(
                HaozGptProblemDetailsHandler
                        .ERROR_DETAIL_REQUEST_ATTRIBUTE,
                "缺少要求的 Scope");
        MockHttpServletResponse response =
                new MockHttpServletResponse();
        response.setHeader(
                HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                "request-1");
        response.setStatus(403);

        assertThat(interceptor.preHandle(
                        request,
                        response,
                        new Object()))
                .isTrue();
        interceptor.afterCompletion(
                request,
                response,
                new Object(),
                null);

        ArgumentCaptor<OpenApiAccessCommand> captor =
                ArgumentCaptor.forClass(
                        OpenApiAccessCommand.class);
        verify(service).recordOpenApi(captor.capture());
        assertThat(captor.getValue()).satisfies(command -> {
            assertThat(command.apiKeyId()).isEqualTo(7L);
            assertThat(command.requestId()).isEqualTo("request-1");
            assertThat(command.traceId()).isEqualTo("trace-1");
            assertThat(command.idempotencyKey()).isEqualTo("idem-1");
            assertThat(command.pathTemplate()).isEqualTo(
                    "/api/open/v1/agents/{agentId}/conversations");
            assertThat(command.responseStatus()).isEqualTo(403);
            assertThat(command.durationMs()).isEqualTo(23L);
            assertThat(command.errorType())
                    .isEqualTo("open-api-scope-denied");
        });
    }
}
