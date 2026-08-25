package com.haozgpt.module.agent.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.OpenAgentService;
import com.haozgpt.module.agent.service.OpenAgentService.CancellationView;
import com.haozgpt.module.agent.service.OpenAgentService.ConversationView;
import com.haozgpt.module.agent.service.OpenAgentService.MessageView;
import com.haozgpt.module.agent.service.OpenAgentService.RunAnswerView;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackCommand;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackView;
import com.haozgpt.module.agent.service.ToolCallService;
import com.haozgpt.module.agent.repository.ToolCallRepository.ConfirmationResolution;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiResourceType;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.api.OpenApiIdempotencyApi;
import com.haozgpt.module.system.api.OpenApiIdempotencyApi.IdempotencyDecision;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.error.HaozGptProblemException;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class OpenAgentControllerTest {

    @Mock
    private OpenAgentService service;

    @Mock
    private ToolCallService toolCallService;

    @Mock
    private OpenApiAuthorizationApi authorizationApi;

    @Mock
    private OpenApiIdempotencyApi idempotencyApi;

    private MockMvc mockMvc;

    /**
     * 创建只包含 Agent 开放接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(new OpenAgentController(
                        service,
                        toolCallService,
                        authorizationApi,
                        idempotencyApi))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .addFilters(new HaozGptRequestIdFilter())
                .build();
        when(authorizationApi.authorize(any(), any(), any(), any()))
                .thenReturn(context());
        when(idempotencyApi.begin(any(), any(), any(), any(), any()))
                .thenReturn(new IdempotencyDecision(91L, false, null, Map.of()));
    }

    /**
     * 验证开放会话创建、消息查询和 Request ID 契约。
     */
    @Test
    void managesOpenConversationOwnedByApiKey() throws Exception {
        when(service.createConversation(eq(3L), eq(7L), eq("crm-42"), eq("售后咨询")))
                .thenReturn(conversation());
        when(service.listMessages(44L, 7L)).thenReturn(List.of(
                new MessageView(
                        81L,
                        "USER",
                        "如何退款？",
                        OffsetDateTime.parse("2026-08-20T08:00:00Z"),
                        null,
                        List.of(),
                        "completed",
                        null,
                        null)));

        mockMvc.perform(post("/api/open/v1/agents/3/conversations")
                        .header("Idempotency-Key", "conversation-1")
                        .header(HaozGptRequestIdFilter.REQUEST_ID_HEADER, "req-conversation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "externalConversationId":"crm-42",
                                  "title":"售后咨询"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string(
                        HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                        "req-conversation"))
                .andExpect(jsonPath("$.id").value(44))
                .andExpect(jsonPath("$.sessionId").value("open-session"));

        mockMvc.perform(get("/api/open/v1/conversations/44/messages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].content").value("如何退款？"));

        verify(authorizationApi).authorize(
                any(),
                eq(OpenApiScope.AGENT_CHAT),
                eq(OpenApiResourceType.AGENT),
                eq(3L));
        verify(authorizationApi).authorize(
                any(),
                eq(OpenApiScope.CONVERSATION_READ),
                eq(OpenApiResourceType.NONE),
                eq(null));
    }

    /**
     * 验证同一运行接口按 Accept 返回 JSON 或 SSE。
     */
    @Test
    void runsConversationAsJsonOrSse() throws Exception {
        when(service.startJsonRun(
                        eq(3L),
                        eq(44L),
                        eq(7L),
                        eq("固定发薪日是几号？"),
                        eq("req-json")))
                .thenReturn(new RunAnswerView(
                        101L,
                        44L,
                        "SUCCEEDED",
                        "固定发薪日为每月 10 日。",
                        List.of(),
                        123L,
                        "req-json",
                        "req-json"));
        when(service.startSseRun(
                        eq(3L),
                        eq(44L),
                        eq(7L),
                        eq("固定发薪日是几号？"),
                        eq("req-sse")))
                .thenReturn(completedEmitter());

        mockMvc.perform(post("/api/open/v1/agents/3/conversations/44/runs")
                        .header(HaozGptRequestIdFilter.REQUEST_ID_HEADER, "req-json")
                        .accept(MediaType.APPLICATION_JSON)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"固定发薪日是几号？\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("固定发薪日为每月 10 日。"))
                .andExpect(jsonPath("$.traceId").value("req-json"));

        mockMvc.perform(post("/api/open/v1/agents/3/conversations/44/runs")
                        .header(HaozGptRequestIdFilter.REQUEST_ID_HEADER, "req-sse")
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"固定发薪日是几号？\"}"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(
                        MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(
                        org.hamcrest.Matchers.startsWith("event:run_started")));
    }

    /**
     * 验证停止运行和工具确认均校验开放 Scope 及资源归属。
     */
    @Test
    void stopsRunAndConfirmsToolCall() throws Exception {
        when(service.stopRun(3L, 44L, 101L, 7L))
                .thenReturn(new CancellationView(101L, "CANCELLING"));
        when(service.requireToolCallOwnership(301L, 7L)).thenReturn(true);
        when(toolCallService.confirm(301L, "confirm-token", "APPROVE"))
                .thenReturn(new ConfirmationResolution(
                        301L,
                        "APPROVED",
                        "RUNNING",
                        true));

        mockMvc.perform(post(
                                "/api/open/v1/agents/3/conversations/44"
                                        + "/runs/101/stop"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLING"));
        mockMvc.perform(post("/api/open/v1/tool-calls/301/confirmation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"token":"confirm-token","decision":"APPROVE"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmationStatus").value("APPROVED"));

        verify(authorizationApi).authorize(
                any(),
                eq(OpenApiScope.TOOL_CONFIRM),
                eq(OpenApiResourceType.NONE),
                eq(null));
    }

    /**
     * 验证开放反馈要求反馈 Scope、幂等键和当前 Key 的 Agent 范围。
     */
    @Test
    void upsertsOpenFeedbackIdempotently() throws Exception {
        FeedbackCommand command = new FeedbackCommand(
                "DISLIKE",
                "INACCURATE",
                "答案不准确");
        when(service.submitFeedback(
                        81L,
                        7L,
                        Set.of(3L),
                        command))
                .thenReturn(feedback());

        mockMvc.perform(put("/api/open/v1/messages/81/feedback")
                        .header("Idempotency-Key", "feedback-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "feedbackType":"DISLIKE",
                                  "category":"INACCURATE",
                                  "content":"答案不准确"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(21))
                .andExpect(jsonPath("$.subjectKeyHash").doesNotExist());

        verify(authorizationApi).authorize(
                any(),
                eq(OpenApiScope.FEEDBACK_WRITE),
                eq(OpenApiResourceType.NONE),
                eq(null));
        verify(service).submitFeedback(81L, 7L, Set.of(3L), command);
        verify(idempotencyApi).begin(
                eq(context()),
                eq("message-feedback-upsert"),
                eq("feedback-1"),
                eq(Map.of(
                        "messageId", 81L,
                        "feedback", command)),
                any());
        verify(idempotencyApi).complete(
                91L,
                "MESSAGE_FEEDBACK",
                "21",
                200,
                Map.of("responseBody", feedback()));
    }

    /**
     * 验证开放反馈失败时保存可重放失败结果。
     */
    @Test
    void recordsIdempotentFailureForOpenFeedback() throws Exception {
        FeedbackCommand command = new FeedbackCommand(
                "DISLIKE",
                null,
                null);
        when(service.submitFeedback(
                        404L,
                        7L,
                        Set.of(3L),
                        command))
                .thenThrow(new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "feedback-not-found",
                        "反馈资源不存在",
                        "助手消息不存在或不属于当前 API Key"));

        mockMvc.perform(put("/api/open/v1/messages/404/feedback")
                        .header("Idempotency-Key", "feedback-failure")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "feedbackType":"DISLIKE"
                                }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type")
                        .value("urn:haozgpt:problem:feedback-not-found"));

        verify(idempotencyApi).fail(
                91L,
                HttpStatus.NOT_FOUND.value(),
                Map.of(
                        "type", "feedback-not-found",
                        "title", "反馈资源不存在",
                        "detail", "助手消息不存在或不属于当前 API Key"));
    }

    /**
     * 验证会话创建重放直接返回首次保存的完整会话响应。
     */
    @Test
    void replaysCompleteConversationWithSameSchema() throws Exception {
        ConversationView conversation = conversation();
        when(service.createConversation(eq(3L), eq(7L), eq("crm-42"), eq("售后咨询")))
                .thenReturn(conversation);
        when(idempotencyApi.begin(any(), any(), any(), any(), any()))
                .thenReturn(
                        new IdempotencyDecision(91L, false, null, Map.of()),
                        new IdempotencyDecision(
                                91L,
                                true,
                                HttpStatus.CREATED.value(),
                                Map.of("responseBody", conversation)));
        String requestBody = """
                {
                  "externalConversationId":"crm-42",
                  "title":"售后咨询"
                }
                """;

        mockMvc.perform(post("/api/open/v1/agents/3/conversations")
                        .header("Idempotency-Key", "conversation-replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(44))
                .andExpect(jsonPath("$.agentId").value(3))
                .andExpect(jsonPath("$.publicationVersion").value(2))
                .andExpect(jsonPath("$.sessionId").value("open-session"))
                .andExpect(jsonPath("$.title").value("售后咨询"))
                .andExpect(jsonPath("$.externalConversationId").value("crm-42"))
                .andExpect(jsonPath("$.createdAt").value("2026-08-20T08:00:00Z"))
                .andExpect(jsonPath("$.updatedAt").value("2026-08-20T08:00:00Z"));
        mockMvc.perform(post("/api/open/v1/agents/3/conversations")
                        .header("Idempotency-Key", "conversation-replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(44))
                .andExpect(jsonPath("$.agentId").value(3))
                .andExpect(jsonPath("$.publicationVersion").value(2))
                .andExpect(jsonPath("$.sessionId").value("open-session"))
                .andExpect(jsonPath("$.title").value("售后咨询"))
                .andExpect(jsonPath("$.externalConversationId").value("crm-42"))
                .andExpect(jsonPath("$.createdAt").value("2026-08-20T08:00:00Z"))
                .andExpect(jsonPath("$.updatedAt").value("2026-08-20T08:00:00Z"));

        verify(idempotencyApi).complete(
                91L,
                "AGENT_CONVERSATION",
                "44",
                HttpStatus.CREATED.value(),
                Map.of("responseBody", conversation));
    }

    /**
     * 验证会话创建异常会终结已经领取的幂等记录。
     */
    @Test
    void finishesIdempotencyClaimWhenConversationCreationFails() throws Exception {
        when(service.createConversation(eq(3L), eq(7L), eq("crm-42"), eq("售后咨询")))
                .thenThrow(new HaozGptProblemException(
                        HttpStatus.CONFLICT,
                        "open-agent-conversation-conflict",
                        "开放 Agent 会话冲突",
                        "外部会话标识已被占用"));

        mockMvc.perform(post("/api/open/v1/agents/3/conversations")
                        .header("Idempotency-Key", "conversation-failure")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "externalConversationId":"crm-42",
                                  "title":"售后咨询"
                                }
                                """))
                .andExpect(status().isConflict());

        verify(idempotencyApi).fail(
                91L,
                HttpStatus.CONFLICT.value(),
                Map.of(
                        "type", "open-agent-conversation-conflict",
                        "title", "开放 Agent 会话冲突",
                        "detail", "外部会话标识已被占用"));
    }

    /**
     * 创建开放请求认证上下文。
     *
     * @return 请求上下文
     */
    private OpenApiRequestContext context() {
        return new OpenApiRequestContext(
                7L,
                "hzg_platform",
                Set.of(
                        OpenApiScope.AGENT_CHAT,
                        OpenApiScope.CONVERSATION_READ,
                        OpenApiScope.TOOL_CONFIRM,
                        OpenApiScope.FEEDBACK_WRITE),
                Set.of(3L),
                Set.of(),
                null);
    }

    /**
     * 创建开放会话测试视图。
     *
     * @return 会话视图
     */
    private ConversationView conversation() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new ConversationView(
                44L,
                3L,
                2L,
                "open-session",
                "售后咨询",
                "crm-42",
                now,
                now);
    }

    /**
     * 创建开放反馈响应。
     *
     * @return 反馈记录
     */
    private FeedbackView feedback() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new FeedbackView(
                21L,
                81L,
                "DISLIKE",
                "INACCURATE",
                "答案不准确",
                now,
                now);
    }

    /**
     * 创建已经结束的 SSE 测试流。
     *
     * @return SSE 发送器
     */
    private SseEmitter completedEmitter() throws Exception {
        SseEmitter emitter = new SseEmitter();
        emitter.send(SseEmitter.event()
                .name("run_started")
                .data(Map.of(
                        "eventType", "run_started",
                        "runId", 101L,
                        "requestId", "req-sse")));
        emitter.complete();
        return emitter;
    }
}
