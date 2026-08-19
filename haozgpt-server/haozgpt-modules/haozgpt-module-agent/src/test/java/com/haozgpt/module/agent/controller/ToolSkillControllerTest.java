package com.haozgpt.module.agent.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.ToolSkillService;
import com.haozgpt.module.agent.service.ToolSkillService.SkillView;
import com.haozgpt.module.agent.service.ToolSkillService.ToolView;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.node.JsonNodeFactory;

class ToolSkillControllerTest {

    @Mock
    private ToolSkillService service;

    private MockMvc mockMvc;

    /**
     * 创建工具技能管理接口测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(new ToolSkillController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证创建 HTTP 工具时响应只返回凭证配置状态。
     */
    @Test
    void createsHttpToolWithoutReturningCredential() throws Exception {
        when(service.createTool(any())).thenReturn(new ToolView(
                1L,
                "订单查询",
                null,
                "GET",
                "https://api.example.com/orders",
                List.of("api.example.com"),
                Map.of(),
                JsonNodeFactory.instance.objectNode(),
                JsonNodeFactory.instance.objectNode(),
                null,
                5000,
                30000,
                1048576,
                262144,
                "Authorization",
                true,
                "ENABLED"));

        mockMvc.perform(post("/api/admin/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "name":"订单查询",
                                  "method":"GET",
                                  "urlTemplate":"https://api.example.com/orders",
                                  "allowedHosts":["api.example.com"],
                                  "requestHeaders":{},
                                  "parameterSchema":{},
                                  "requestBodyTemplate":{},
                                  "connectTimeoutMs":5000,
                                  "readTimeoutMs":30000,
                                  "maxResponseBytes":1048576,
                                  "maxOutputBytes":262144,
                                  "credentialHeader":"Authorization",
                                  "credential":"Bearer secret",
                                  "status":"ENABLED"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.credentialConfigured").value(true))
                .andExpect(jsonPath("$.credential").doesNotExist());

        verify(service).createTool(any());
    }

    /**
     * 验证声明式技能可以通过管理接口导入。
     */
    @Test
    void createsDeclarativeSkill() throws Exception {
        when(service.createSkill(any())).thenReturn(new SkillView(
                1L,
                "订单售后",
                null,
                "回答前查询订单",
                List.of(),
                List.of(1L),
                "ENABLED",
                "VALID"));

        mockMvc.perform(post("/api/admin/v1/skills")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "manifest":{
                                    "schemaVersion":1,
                                    "name":"订单售后",
                                    "prompt":"回答前查询订单",
                                    "knowledgeBaseIds":[],
                                    "toolIds":[1]
                                  },
                                  "status":"ENABLED"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("订单售后"))
                .andExpect(jsonPath("$.validationResult").value("VALID"));
    }

    /**
     * 验证工具技能管理 Controller 和公开方法都有 springdoc 注解。
     */
    @Test
    void declaresSpringdocAnnotations() {
        assert ToolSkillController.class.isAnnotationPresent(Tag.class);
        for (var method : ToolSkillController.class.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                assert method.isAnnotationPresent(Operation.class);
            }
        }
    }
}
