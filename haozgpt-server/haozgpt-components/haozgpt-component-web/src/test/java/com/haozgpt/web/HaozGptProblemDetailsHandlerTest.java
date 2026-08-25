package com.haozgpt.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.error.HaozGptProblemException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class HaozGptProblemDetailsHandlerTest {

    /**
     * 验证稳定错误类型和安全说明会写入当前请求属性。
     */
    @Test
    void exposesStableErrorFactsForAccessLogging() {
        MockHttpServletRequest request =
                new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(
                        request,
                        new MockHttpServletResponse()));
        try {
            HaozGptProblemDetailsHandler handler =
                    new HaozGptProblemDetailsHandler();

            handler.handleProblemException(
                    new HaozGptProblemException(
                            HttpStatus.FORBIDDEN,
                            "open-api-scope-denied",
                            "开放 API 无权访问",
                            "缺少要求的 Scope"));

            assertThat(request.getAttribute(
                            HaozGptProblemDetailsHandler
                                    .ERROR_TYPE_REQUEST_ATTRIBUTE))
                    .isEqualTo("open-api-scope-denied");
            assertThat(request.getAttribute(
                            HaozGptProblemDetailsHandler
                                    .ERROR_DETAIL_REQUEST_ATTRIBUTE))
                    .isEqualTo("缺少要求的 Scope");
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }
}
