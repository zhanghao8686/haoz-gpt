package com.haozgpt.module.agent.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.ChannelCallbackService;
import com.haozgpt.module.agent.service.ChannelCallbackService.CallbackResult;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ChannelCallbackControllerTest {

    @Mock
    private ChannelCallbackService service;

    private MockMvc mockMvc;

    /**
     * 创建只包含官方回调接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new ChannelCallbackController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .addFilters(new HaozGptRequestIdFilter())
                .build();
    }

    /**
     * 验证 GET 挑战和 POST 消息不依赖管理会话。
     */
    @Test
    void exposesPublicProtocolCallbackContract() throws Exception {
        when(service.verifyChallenge(eq("ding-key"), any()))
                .thenReturn("challenge-ok");
        when(service.handleMessage(
                        eq("ding-key"),
                        any(),
                        eq("request-1"),
                        eq("127.0.0.1")))
                .thenReturn(new CallbackResult("success", 91L, false));

        mockMvc.perform(get("/api/callback/v1/channels/ding-key")
                        .param("timestamp", "1787200000")
                        .param("nonce", "nonce")
                        .param("signature", "signature"))
                .andExpect(status().isOk())
                .andExpect(content().string("challenge-ok"));
        mockMvc.perform(post("/api/callback/v1/channels/ding-key")
                        .header(HaozGptRequestIdFilter.REQUEST_ID_HEADER, "request-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"msgId\":\"event-1\"}"))
                .andExpect(status().isOk())
                .andExpect(content().string("success"));

        verify(service).handleMessage(
                eq("ding-key"),
                any(),
                eq("request-1"),
                eq("127.0.0.1"));
    }
}
