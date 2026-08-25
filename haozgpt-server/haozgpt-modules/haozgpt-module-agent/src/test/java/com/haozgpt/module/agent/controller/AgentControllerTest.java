package com.haozgpt.module.agent.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.AgentDraftService;
import com.haozgpt.module.agent.service.AgentDraftService.AgentDraftPage;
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
     * 验证 Agent 管理列表将筛选条件交给分页服务并返回稳定分页结构。
     */
    @Test
    void listsPagedAgentsWithManagementFilters() throws Exception {
        when(service.list(any(AgentDraftService.AgentDraftQuery.class)))
                .thenReturn(new AgentDraftPage(
                2,
                20,
                1,
                1,
                List.of(new AgentDraftView(
                        3L,
                        "CONVERSATION",
                        "客服助手",
                        "回答产品问题",
                        "DRAFT",
                        false,
                        "MINIO",
                        "haozgpt",
                        "avatars/3.png",
                        7L,
                        "只根据可靠信息回答",
                        2L,
                        List.of(11L),
                        null,
                        null))));

        mockMvc.perform(get("/api/admin/v1/agents")
                        .param("page", "2")
                        .param("size", "20")
                        .param("keyword", "客服")
                        .param("agentType", "CONVERSATION")
                        .param("enabled", "false")
                        .param("status", "DRAFT")
                        .param("updatedFrom", "2026-08-01T00:00:00Z")
                        .param("updatedTo", "2026-08-20T23:59:59Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].enabled").value(false))
                .andExpect(jsonPath("$.items[0].avatarObjectKey").value("avatars/3.png"));

        verify(service).list(argThat((AgentDraftService.AgentDraftQuery query) ->
                query.page() == 2
                        && query.size() == 20
                        && "客服".equals(query.keyword())
                        && query.agentType() == com.haozgpt.module.agent.service.AgentType.CONVERSATION
                        && Boolean.FALSE.equals(query.enabled())
                        && "DRAFT".equals(query.status())
                        && query.updatedFrom() != null
                        && query.updatedTo() != null));
    }

    /**
     * 验证管理接口可以单独启停 Agent。
     */
    @Test
    void updatesAgentEnabledState() throws Exception {
        when(service.updateEnabled(3L, false)).thenReturn(new AgentDraftView(
                3L,
                "CONVERSATION",
                "客服助手",
                null,
                "DRAFT",
                false,
                null,
                null,
                null,
                7L,
                "回答问题",
                1L,
                List.of(),
                null,
                null));

        mockMvc.perform(put("/api/admin/v1/agents/3/enabled")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(3))
                .andExpect(jsonPath("$.enabled").value(false));

        verify(service).updateEnabled(3L, false);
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
