package com.haozgpt.module.system.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class OpenApiAuthenticationInterceptorTest {

    /**
     * 验证开放接口拦截器独立认证 Bearer Key 并写入请求上下文。
     */
    @Test
    void authenticatesBearerKeyIntoRequestContext() {
        OpenApiAuthorizationApi authorizationApi =
                org.mockito.Mockito.mock(OpenApiAuthorizationApi.class);
        OpenApiRequestContext context = new OpenApiRequestContext(
                7L,
                "hzg_prefix",
                Set.of(OpenApiScope.AGENT_CHAT),
                Set.of(3L),
                Set.of(),
                null);
        when(authorizationApi.authenticateAndConsume(
                        "Bearer hzg_secret",
                        "127.0.0.1"))
                .thenReturn(context);
        OpenApiAuthenticationInterceptor interceptor =
                new OpenApiAuthenticationInterceptor(authorizationApi);
        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/api/open/v1/agents/3/runs");
        request.setRemoteAddr("127.0.0.1");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer hzg_secret");

        assertThat(interceptor.preHandle(
                        request,
                        new MockHttpServletResponse(),
                        new Object()))
                .isTrue();
        assertThat(request.getAttribute(OpenApiAuthorizationApi.REQUEST_CONTEXT_ATTRIBUTE))
                .isSameAs(context);
        verify(authorizationApi).authenticateAndConsume(
                "Bearer hzg_secret",
                "127.0.0.1");
    }
}
