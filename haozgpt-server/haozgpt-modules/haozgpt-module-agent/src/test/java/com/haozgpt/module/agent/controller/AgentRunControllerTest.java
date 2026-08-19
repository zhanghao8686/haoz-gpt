package com.haozgpt.module.agent.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.AgentRunService;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class AgentRunControllerTest {

    @Mock
    private AgentRunService service;

    private MockMvc mockMvc;

    /**
     * 创建只包含 Agent 调试接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(new AgentRunController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .addFilters(new HaozGptRequestIdFilter())
                .build();
    }

    /**
     * 验证调试接口返回事件流，并以 run_started 作为首个事件。
     */
    @Test
    void startsDebugRunWithRunStartedEventFirst() throws Exception {
        SseEmitter emitter = new SseEmitter();
        emitter.send(SseEmitter.event()
                .name("run_started")
                .data(Map.of(
                        "eventType", "run_started",
                        "runId", 9L,
                        "source", "DRAFT")));
        emitter.complete();
        when(service.startDebugRun(3L, "如何接入知识库？", "session-1", "request-1"))
                .thenReturn(emitter);

        mockMvc.perform(post("/api/admin/v1/agents/3/debug-runs")
                        .header("X-Request-Id", "request-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(
                                """
                                {
                                  "message":"如何接入知识库？",
                                  "sessionId":"session-1"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(org.hamcrest.Matchers.startsWith(
                        "event:run_started")));

        verify(service).startDebugRun(3L, "如何接入知识库？", "session-1", "request-1");
    }

    /**
     * 验证超长请求 ID 使用过滤器规范化结果，不直接写入运行记录。
     */
    @Test
    void usesNormalizedRequestIdFromFilter() throws Exception {
        SseEmitter emitter = new SseEmitter();
        emitter.complete();
        when(service.startDebugRun(
                        eq(3L),
                        eq("测试请求 ID"),
                        eq("session-1"),
                        anyString()))
                .thenReturn(emitter);
        String oversizedRequestId = "x".repeat(65);

        var result = mockMvc.perform(post("/api/admin/v1/agents/3/debug-runs")
                        .header(HaozGptRequestIdFilter.REQUEST_ID_HEADER, oversizedRequestId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(
                                """
                                {
                                  "message":"测试请求 ID",
                                  "sessionId":"session-1"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(header().exists(HaozGptRequestIdFilter.REQUEST_ID_HEADER))
                .andReturn();

        ArgumentCaptor<String> requestIdCaptor = ArgumentCaptor.forClass(String.class);
        verify(service).startDebugRun(
                eq(3L),
                eq("测试请求 ID"),
                eq("session-1"),
                requestIdCaptor.capture());
        assertThat(requestIdCaptor.getValue())
                .isEqualTo(result.getResponse().getHeader(
                        HaozGptRequestIdFilter.REQUEST_ID_HEADER))
                .hasSize(36)
                .isNotEqualTo(oversizedRequestId);
    }

    /**
     * 验证调试请求拒绝空消息。
     */
    @Test
    void rejectsBlankDebugMessage() throws Exception {
        mockMvc.perform(post("/api/admin/v1/agents/3/debug-runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content("{\"message\":\"\",\"sessionId\":\"session-1\"}"))
                .andExpect(status().isBadRequest());
    }

    /**
     * 验证 Controller 和公开接口都声明 springdoc 注解。
     */
    @Test
    void declaresSpringdocAnnotations() {
        assert AgentRunController.class.isAnnotationPresent(Tag.class);
        for (var method : AgentRunController.class.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                assert method.isAnnotationPresent(Operation.class);
            }
        }
    }
}
