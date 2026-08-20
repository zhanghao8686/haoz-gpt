package com.haozgpt.module.agent.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.AgentRunDetailService;
import com.haozgpt.module.agent.service.AgentRunDetailService.AgentRunDetail;
import com.haozgpt.module.agent.service.AgentRunDetailService.AgentRunStep;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.error.HaozGptProblemException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

class AgentRunDetailControllerTest {

    @Mock
    private AgentRunDetailService service;

    private MockMvc mockMvc;

    /**
     * 创建只包含运行详情接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new AgentRunDetailController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证运行详情接口返回版本、节点和安全摘要。
     */
    @Test
    void returnsRunDetail() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        OffsetDateTime startedAt = OffsetDateTime.parse("2026-08-19T08:00:00Z");
        when(service.get(9L)).thenReturn(new AgentRunDetail(
                9L,
                3L,
                "CONVERSATION",
                "DRAFT",
                6L,
                6L,
                "SUCCEEDED",
                startedAt,
                startedAt.plusSeconds(1),
                1000L,
                null,
                null,
                null,
                "request-1",
                "{\"message\":\"***\"}",
                "回答",
                List.of(new AgentRunStep(
                        1,
                        "conversation-llm",
                        "LLM",
                        "SUCCEEDED",
                        startedAt,
                        startedAt.plusNanos(120_000_000),
                        120L,
                        objectMapper.readTree("{\"modelConfigId\":7}"),
                        objectMapper.readTree("{\"model\":\"qwen-plus\"}"),
                        null,
                        null))));

        mockMvc.perform(get("/api/admin/v1/agent-runs/9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agentType").value("CONVERSATION"))
                .andExpect(jsonPath("$.definitionVersion").value(6))
                .andExpect(jsonPath("$.steps[0].nodeId").value("conversation-llm"))
                .andExpect(jsonPath("$.steps[0].outputSummary.model").value("qwen-plus"));
    }

    /**
     * 验证无权访问的运行详情返回稳定 404 Problem Details。
     */
    @Test
    void returnsNotFoundProblemForHiddenRun() throws Exception {
        when(service.get(9L)).thenThrow(new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "agent-run-not-found",
                "运行记录不存在",
                "运行记录不存在或无权访问"));

        mockMvc.perform(get("/api/admin/v1/agent-runs/9"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type")
                        .value("urn:haozgpt:problem:agent-run-not-found"))
                .andExpect(jsonPath("$.title").value("运行记录不存在"));
    }

    /**
     * 验证运行详情接口声明 springdoc 注解。
     */
    @Test
    void declaresSpringdocAnnotations() {
        assert AgentRunDetailController.class.isAnnotationPresent(Tag.class);
        for (var method : AgentRunDetailController.class.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                assert method.isAnnotationPresent(Operation.class);
            }
        }
    }
}
