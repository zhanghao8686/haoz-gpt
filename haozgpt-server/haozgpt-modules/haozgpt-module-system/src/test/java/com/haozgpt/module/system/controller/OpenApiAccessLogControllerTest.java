package com.haozgpt.module.system.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.system.service.OpenApiAccessLogService;
import com.haozgpt.module.system.service.OpenApiAccessLogService.AccessLogPage;
import com.haozgpt.module.system.service.OpenApiAccessLogService.AccessLogView;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OpenApiAccessLogControllerTest {

    @Mock
    private OpenApiAccessLogService service;

    private MockMvc mockMvc;

    /**
     * 创建开放访问日志接口测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new OpenApiAccessLogController(service))
                .build();
    }

    /**
     * 验证管理端可按请求链路、Key、路径和状态筛选访问日志。
     */
    @Test
    void listsFilteredOpenApiAccessLogs() throws Exception {
        String pathTemplate =
                "/api/open/v1/agents/{agentId}/conversations";
        AccessLogView view = new AccessLogView(
                31L,
                "OPEN_API",
                7L,
                null,
                3L,
                null,
                11L,
                null,
                "request-1",
                "trace-1",
                "POST",
                pathTemplate,
                403,
                "HIGH",
                23L,
                "open-api-scope-denied",
                "缺少要求的 Scope",
                OffsetDateTime.parse("2026-08-20T08:00:00Z"));
        when(service.list(
                        1,
                        20,
                        "request-1",
                        "trace-1",
                        7L,
                        pathTemplate,
                        403))
                .thenReturn(new AccessLogPage(
                        1,
                        20,
                        1,
                        1,
                        List.of(view)));

        mockMvc.perform(get(
                        "/api/admin/v1/open-platform/access-logs")
                        .param("requestId", "request-1")
                        .param("traceId", "trace-1")
                        .param("apiKeyId", "7")
                        .param("pathTemplate", pathTemplate)
                        .param("responseStatus", "403"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].requestId")
                        .value("request-1"))
                .andExpect(jsonPath("$.items[0].traceId")
                        .value("trace-1"))
                .andExpect(jsonPath("$.items[0].responseStatus")
                        .value(403));

        verify(service).list(
                1,
                20,
                "request-1",
                "trace-1",
                7L,
                pathTemplate,
                403);
    }
}
