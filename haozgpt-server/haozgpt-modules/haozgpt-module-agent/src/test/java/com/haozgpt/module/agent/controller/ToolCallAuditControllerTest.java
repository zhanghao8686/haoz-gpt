package com.haozgpt.module.agent.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.repository.ToolCallRepository.ToolCallAuditPage;
import com.haozgpt.module.agent.repository.ToolCallRepository.ToolCallAuditQuery;
import com.haozgpt.module.agent.service.ToolCallService;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ToolCallAuditControllerTest {

    @Mock
    private ToolCallService service;

    private MockMvc mockMvc;

    /**
     * 创建只包含管理端工具审计接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(new ToolCallAuditController(service))
                .build();
    }

    /**
     * 验证管理端分页参数和筛选条件会转换为稳定仓储查询。
     */
    @Test
    void listsFilteredToolCallAuditPage() throws Exception {
        ToolCallAuditQuery query = new ToolCallAuditQuery(
                OffsetDateTime.parse("2026-08-20T08:00:00Z"),
                OffsetDateTime.parse("2026-08-20T09:00:00Z"),
                11L,
                21L,
                31L,
                "FAILED",
                "BLOCKED",
                422,
                20,
                20);
        when(service.listAudit(query)).thenReturn(new ToolCallAuditPage(List.of(), 0));

        mockMvc.perform(get("/api/admin/v1/tool-calls")
                        .queryParam("page", "2")
                        .queryParam("size", "20")
                        .queryParam("createdFrom", "2026-08-20T08:00:00Z")
                        .queryParam("createdTo", "2026-08-20T09:00:00Z")
                        .queryParam("agentId", "11")
                        .queryParam("toolId", "21")
                        .queryParam("conversationId", "31")
                        .queryParam("callStatus", "FAILED")
                        .queryParam("securityStatus", "BLOCKED")
                        .queryParam("httpStatus", "422"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.total").value(0));

        verify(service).listAudit(query);
    }
}
