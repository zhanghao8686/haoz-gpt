package com.haozgpt.module.agent.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.AgentDraftService;
import com.haozgpt.module.agent.service.AgentDraftService.AgentDraftView;
import com.haozgpt.module.agent.service.AgentDraftService.WorkflowDraftView;
import com.haozgpt.module.agent.service.ConversationAgentDraftService;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

class AgentControllerTest {

    @Mock
    private AgentDraftService service;

    @Mock
    private ConversationAgentDraftService conversationService;

    private MockMvc mockMvc;

    /**
     * 创建只包含 Agent 管理接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(new AgentController(service, conversationService))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证管理接口可以创建最小 Agent 草稿。
     */
    @Test
    void createsAgentDraftThroughAdminApi() throws Exception {
        when(service.create(any())).thenReturn(new AgentDraftView(
                3L,
                "客服助手",
                "回答产品问题",
                "DRAFT",
                7L,
                "只根据可靠信息回答",
                0L,
                List.of(),
                null,
                null));

        mockMvc.perform(post("/api/admin/v1/agents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "name":"客服助手",
                                  "description":"回答产品问题",
                                  "modelConfigId":7,
                                  "systemPrompt":"只根据可靠信息回答",
                                  "knowledgeBaseIds":[],
                                  "agentType":"WORKFLOW"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(3))
                .andExpect(jsonPath("$.draftVersion").value(0));

        verify(service).create(any());
    }

    /**
     * 验证创建接口要求显式选择 Agent 类型。
     */
    @Test
    void rejectsCreationWithoutAgentType() throws Exception {
        mockMvc.perform(post("/api/admin/v1/agents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "name":"客服助手",
                                  "modelConfigId":7,
                                  "systemPrompt":"只根据可靠信息回答",
                                  "knowledgeBaseIds":[]
                                }
                                """))
                .andExpect(status().isBadRequest());
    }

    /**
     * 验证工作流保存接口返回新的草稿版本。
     */
    @Test
    void savesWorkflowDraftThroughAdminApi() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        when(service.saveWorkflow(any(Long.class), any())).thenReturn(new WorkflowDraftView(
                2L,
                1,
                objectMapper.readTree("{\"schemaVersion\":1,\"nodes\":[],\"edges\":[]}")));

        mockMvc.perform(post("/api/admin/v1/agents/3/workflow-drafts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "workflow":{"schemaVersion":1,"nodes":[],"edges":[]}
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.schemaVersion").value(1));
    }

    /**
     * 验证 Controller 和公开管理方法都有 springdoc 注解。
     */
    @Test
    void declaresSpringdocAnnotations() {
        assert AgentController.class.isAnnotationPresent(Tag.class);
        for (var method : AgentController.class.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                assert method.isAnnotationPresent(Operation.class);
            }
        }
    }
}
