package com.haozgpt.module.agent.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.repository.ToolCallRepository.ConfirmationResolution;
import com.haozgpt.module.agent.service.ToolCallService;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.error.HaozGptProblemException;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ToolCallControllerTest {

    @Mock
    private ToolCallService service;

    private MockMvc mockMvc;

    /**
     * 创建只包含公开工具确认接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(new ToolCallController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .addFilters(new HaozGptRequestIdFilter())
                .build();
    }

    /**
     * 验证同意确认时原样返回服务处理结果。
     */
    @Test
    void approvesToolCall() throws Exception {
        when(service.confirm(41L, "confirm-token", "APPROVE"))
                .thenReturn(new ConfirmationResolution(
                        41L,
                        "APPROVED",
                        "PENDING",
                        true));

        mockMvc.perform(post("/api/public/v1/tool-calls/41/confirmation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "confirmationToken":"confirm-token",
                                  "decision":"APPROVE"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(header().exists(HaozGptRequestIdFilter.REQUEST_ID_HEADER))
                .andExpect(jsonPath("$.toolCallId").value(41))
                .andExpect(jsonPath("$.confirmationStatus").value("APPROVED"))
                .andExpect(jsonPath("$.callStatus").value("PENDING"))
                .andExpect(jsonPath("$.accepted").value(true));

        verify(service).confirm(41L, "confirm-token", "APPROVE");
    }

    /**
     * 验证拒绝确认时原样返回服务处理结果。
     */
    @Test
    void rejectsToolCall() throws Exception {
        when(service.confirm(42L, "reject-token", "REJECT"))
                .thenReturn(new ConfirmationResolution(
                        42L,
                        "REJECTED",
                        "REJECTED",
                        true));

        mockMvc.perform(post("/api/public/v1/tool-calls/42/confirmation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "confirmationToken":"reject-token",
                                  "decision":"REJECT"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.toolCallId").value(42))
                .andExpect(jsonPath("$.confirmationStatus").value("REJECTED"))
                .andExpect(jsonPath("$.callStatus").value("REJECTED"))
                .andExpect(jsonPath("$.accepted").value(true));

        verify(service).confirm(42L, "reject-token", "REJECT");
    }

    /**
     * 验证非法决定由服务错误映射为统一 Problem Details。
     */
    @Test
    void mapsInvalidDecisionProblemFromService() throws Exception {
        when(service.confirm(43L, "confirm-token", "ALLOW"))
                .thenThrow(confirmationInvalid("确认决定只允许 APPROVE 或 REJECT"));

        mockMvc.perform(post("/api/public/v1/tool-calls/43/confirmation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "confirmationToken":"confirm-token",
                                  "decision":"ALLOW"
                                }
                                """))
                .andExpect(status().is(422))
                .andExpect(header().exists(HaozGptRequestIdFilter.REQUEST_ID_HEADER))
                .andExpect(jsonPath("$.type")
                        .value("urn:haozgpt:problem:tool-confirmation-invalid"))
                .andExpect(jsonPath("$.title").value("工具确认无效"))
                .andExpect(jsonPath("$.requestId").isNotEmpty());

        verify(service).confirm(43L, "confirm-token", "ALLOW");
    }

    /**
     * 验证空确认凭证由服务错误映射为统一 Problem Details。
     */
    @Test
    void mapsBlankTokenProblemFromService() throws Exception {
        when(service.confirm(44L, "", "APPROVE"))
                .thenThrow(confirmationInvalid("确认凭证不能为空"));

        mockMvc.perform(post("/api/public/v1/tool-calls/44/confirmation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "confirmationToken":"",
                                  "decision":"APPROVE"
                                }
                                """))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.type")
                        .value("urn:haozgpt:problem:tool-confirmation-invalid"))
                .andExpect(jsonPath("$.detail").value("确认凭证不能为空"))
                .andExpect(jsonPath("$.requestId").isNotEmpty());

        verify(service).confirm(44L, "", "APPROVE");
    }

    /**
     * 创建工具确认输入错误。
     *
     * @param detail 错误说明
     * @return 工具确认错误
     */
    private HaozGptProblemException confirmationInvalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "tool-confirmation-invalid",
                "工具确认无效",
                detail);
    }
}
