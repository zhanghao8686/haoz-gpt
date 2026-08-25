package com.haozgpt.module.agent.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationDetail;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationPage;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationState;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.CustomerMessage;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ServiceRecord;
import com.haozgpt.module.agent.service.CustomerServiceService;
import com.haozgpt.module.agent.service.CustomerServiceService.CustomerServiceQuery;
import com.haozgpt.module.agent.service.CustomerServiceService.RecommendationDraft;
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

class CustomerServiceControllerTest {

    @Mock
    private CustomerServiceService service;

    private MockMvc mockMvc;

    /**
     * 创建人工客服管理接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new CustomerServiceController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证等待列表、详情、接管、释放、结束和追加动作接口。
     */
    @Test
    void exposesCustomerServiceConversationActions() throws Exception {
        ConversationState waiting = conversation("WAITING_HUMAN", null);
        ConversationState human = conversation("HUMAN", 7L);
        ConversationState bot = conversation("BOT", null);
        ConversationState ended = conversation("ENDED", null);
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        ServiceRecord note = new ServiceRecord(
                81L,
                31L,
                "NOTE_ADDED",
                7L,
                null,
                null,
                "重点客户",
                new ObjectMapper().createObjectNode(),
                now);
        CustomerMessage message = new CustomerMessage(
                91L,
                "HUMAN",
                "已为你处理",
                7L,
                now);
        CustomerServiceQuery query =
                new CustomerServiceQuery(1, 20, "WAITING_HUMAN", null);
        when(service.list(query))
                .thenReturn(new ConversationPage(List.of(waiting), 1));
        when(service.detail(31L))
                .thenReturn(new ConversationDetail(
                        waiting,
                        List.of(),
                        List.of()));
        when(service.claim(31L)).thenReturn(human);
        when(service.release(31L)).thenReturn(bot);
        when(service.end(31L)).thenReturn(ended);
        when(service.addNote(31L, "重点客户")).thenReturn(note);
        when(service.sendMessage(31L, "已为你处理")).thenReturn(message);
        when(service.recommend(31L))
                .thenReturn(new RecommendationDraft("建议先核对订单号"));

        mockMvc.perform(get("/api/admin/v1/customer-service/conversations")
                        .queryParam("status", "WAITING_HUMAN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].serviceStatus")
                        .value("WAITING_HUMAN"));
        mockMvc.perform(get(
                                "/api/admin/v1/customer-service/conversations/31"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversation.id").value(31));
        mockMvc.perform(post(
                                "/api/admin/v1/customer-service/conversations/31/claim"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceStatus").value("HUMAN"));
        mockMvc.perform(post(
                                "/api/admin/v1/customer-service/conversations/31/release"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceStatus").value("BOT"));
        mockMvc.perform(post(
                                "/api/admin/v1/customer-service/conversations/31/end"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceStatus").value("ENDED"));
        mockMvc.perform(post(
                                "/api/admin/v1/customer-service/conversations/31/notes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"note":"重点客户"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.actionType").value("NOTE_ADDED"));
        mockMvc.perform(post(
                                "/api/admin/v1/customer-service/conversations/31/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"content":"已为你处理"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("HUMAN"));
        mockMvc.perform(post(
                                "/api/admin/v1/customer-service/conversations/31/recommendations"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.draft").value("建议先核对订单号"));

        verify(service).list(query);
    }

    /**
     * 创建测试使用的会话状态。
     *
     * @param status 客服状态
     * @param assignedUserId 当前处理人
     * @return 会话状态
     */
    private ConversationState conversation(
            String status,
            Long assignedUserId) {
        return new ConversationState(
                31L,
                3L,
                "客服 Agent",
                null,
                "退款咨询",
                "访客",
                status,
                assignedUserId,
                OffsetDateTime.parse("2026-08-21T08:00:00Z"));
    }
}
