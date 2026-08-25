package com.haozgpt.module.agent.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.IntentRoutingService;
import com.haozgpt.module.agent.service.IntentRoutingService.IntentRouteView;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

class IntentRouteControllerTest {

    @Mock
    private IntentRoutingService service;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private MockMvc mockMvc;

    /**
     * 创建只包含意图路由接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(new IntentRouteController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证意图路由列表和增删改接口保持稳定契约。
     */
    @Test
    void managesIntentRoutesThroughAdminApi() throws Exception {
        IntentRouteView route = route();
        when(service.list(3L)).thenReturn(List.of(route));
        when(service.create(any(Long.class), any())).thenReturn(route);
        when(service.update(any(Long.class), any(Long.class), any())).thenReturn(route);

        mockMvc.perform(get("/api/admin/v1/agents/3/intent-routes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].intentCode").value("PAYROLL"))
                .andExpect(jsonPath("$[0].targetType").value("KNOWLEDGE_QA"));

        String request = objectMapper.writeValueAsString(new IntentRouteController.IntentRouteRequest(
                "PAYROLL",
                "薪资咨询",
                "处理薪资制度问题",
                "HYBRID",
                objectMapper.readTree(
                        "{\"schemaVersion\":1,\"keywords\":[\"发薪\"]}"),
                "KNOWLEDGE_QA",
                objectMapper.createObjectNode(),
                10,
                true,
                false));
        mockMvc.perform(post("/api/admin/v1/agents/3/intent-routes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(5));
        mockMvc.perform(put("/api/admin/v1/agents/3/intent-routes/5")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("薪资咨询"));
        mockMvc.perform(delete("/api/admin/v1/agents/3/intent-routes/5"))
                .andExpect(status().isNoContent());

        verify(service).delete(3L, 5L);
    }

    /**
     * 创建控制器契约使用的意图路由视图。
     *
     * @return 意图路由视图
     */
    private IntentRouteView route() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new IntentRouteView(
                5L,
                3L,
                "PAYROLL",
                "薪资咨询",
                "处理薪资制度问题",
                "HYBRID",
                objectMapper.readTree(
                        "{\"schemaVersion\":1,\"keywords\":[\"发薪\"]}"),
                "KNOWLEDGE_QA",
                objectMapper.createObjectNode(),
                10,
                true,
                false,
                now,
                now);
    }
}
