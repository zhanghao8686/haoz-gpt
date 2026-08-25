package com.haozgpt.module.agent.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.ChannelAccessGateway;
import com.haozgpt.module.agent.service.ChannelAccessGateway.CancellationView;
import com.haozgpt.module.agent.service.ChannelAccessGateway.EmbedSessionView;
import com.haozgpt.module.agent.service.ChannelAccessGateway.PublicChannelView;
import com.haozgpt.module.agent.service.ChannelAccessGateway.PublicConversationView;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackCommand;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackView;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class PublicChannelControllerTest {

    @Mock
    private ChannelAccessGateway gateway;

    private MockMvc mockMvc;

    /**
     * 创建只包含公开渠道接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new PublicChannelController(gateway))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .addFilters(new HaozGptRequestIdFilter())
                .build();
    }

    /**
     * 验证公开配置、会话创建、恢复和停止接口的安全契约。
     */
    @Test
    void managesPublicConversationThroughChannelContract() throws Exception {
        PublicChannelView channel = channel();
        PublicConversationView conversation = conversation();
        when(gateway.getPublicConfiguration(eq("web-key"), any()))
                .thenReturn(channel);
        when(gateway.createConversation(
                        eq("web-key"),
                        eq("visitor-1"),
                        eq("张三"),
                        any()))
                .thenReturn(conversation);
        when(gateway.getConversation(
                        eq("web-key"),
                        eq(44L),
                        eq("session-token"),
                        any()))
                .thenReturn(conversation);
        when(gateway.stopConversationRun(
                        eq("web-key"),
                        eq(44L),
                        eq(91L),
                        eq("session-token"),
                        any()))
                .thenReturn(new CancellationView(91L, "CANCELLING"));

        mockMvc.perform(get("/api/public/v1/channels/web-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agentName").value("客服助手"))
                .andExpect(jsonPath("$.systemPrompt").doesNotExist());
        mockMvc.perform(post("/api/public/v1/channels/web-key/conversations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "subjectKey":"visitor-1",
                                  "subjectDisplayName":"张三"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(44))
                .andExpect(jsonPath("$.sessionToken").value("session-token"));
        mockMvc.perform(get(
                                "/api/public/v1/channels/web-key/conversations/44")
                        .header(
                                PublicChannelController.SESSION_TOKEN_HEADER,
                                "session-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages").isArray());
        mockMvc.perform(post(
                                "/api/public/v1/channels/web-key"
                                        + "/conversations/44/runs/91/stop")
                        .header(
                                PublicChannelController.SESSION_TOKEN_HEADER,
                                "session-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLING"));
    }

    /**
     * 验证公开运行和重新生成都返回真实 SSE。
     */
    @Test
    void streamsRunsAndRegenerationThroughPublicConversation() throws Exception {
        SseEmitter runEmitter = completedEmitter(91L);
        SseEmitter regenerateEmitter = completedEmitter(92L);
        when(gateway.startConversationRun(
                        eq("web-key"),
                        eq(44L),
                        eq("固定发薪日是几号？"),
                        eq("session-token"),
                        eq("request-run"),
                        any()))
                .thenReturn(runEmitter);
        when(gateway.regenerateConversationMessage(
                        eq("web-key"),
                        eq(44L),
                        eq(81L),
                        eq("session-token"),
                        eq("request-regenerate"),
                        any()))
                .thenReturn(regenerateEmitter);

        mockMvc.perform(post(
                                "/api/public/v1/channels/web-key"
                                        + "/conversations/44/runs")
                        .header(
                                PublicChannelController.SESSION_TOKEN_HEADER,
                                "session-token")
                        .header(HaozGptRequestIdFilter.REQUEST_ID_HEADER, "request-run")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content("{\"message\":\"固定发薪日是几号？\"}"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(
                        MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(
                        org.hamcrest.Matchers.startsWith("event:run_started")));

        mockMvc.perform(post(
                                "/api/public/v1/channels/web-key"
                                        + "/conversations/44/messages/81/regenerate")
                        .header(
                                PublicChannelController.SESSION_TOKEN_HEADER,
                                "session-token")
                        .header(
                                HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                                "request-regenerate")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(
                        MediaType.TEXT_EVENT_STREAM));
    }

    /**
     * 验证 Embed 初始化校验浏览器来源并返回短期会话。
     */
    @Test
    void initializesEmbedSessionWithoutReturningChannelSecret() throws Exception {
        when(gateway.createEmbedSession(
                        eq("embed-key"),
                        eq("visitor-1"),
                        eq("张三"),
                        eq("1.0.0"),
                        any()))
                .thenReturn(new EmbedSessionView(
                        channel(),
                        conversation(),
                        "1.0.0"));

        mockMvc.perform(post("/api/public/v1/embed/embed-key/session")
                        .header("Origin", "https://allowed.example.com")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "subjectKey":"visitor-1",
                                  "subjectDisplayName":"张三",
                                  "componentVersion":"1.0.0"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string(
                        "Access-Control-Allow-Origin",
                        "https://allowed.example.com"))
                .andExpect(jsonPath("$.conversation.sessionToken")
                        .value("session-token"))
                .andExpect(jsonPath("$.channel.secret").doesNotExist());
    }

    /**
     * 验证公开消息反馈只接收会话令牌和反馈内容。
     */
    @Test
    void acceptsPublicMessageFeedback() throws Exception {
        when(gateway.submitMessageFeedback(
                        eq(81L),
                        eq("session-token"),
                        eq(new FeedbackCommand(
                                "DISLIKE",
                                "INACCURATE",
                                "答案不准确")),
                        any()))
                .thenReturn(feedback());

        mockMvc.perform(put("/api/public/v1/messages/81/feedback")
                        .header(
                                PublicChannelController.SESSION_TOKEN_HEADER,
                                "session-token")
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
    }

    /**
     * 验证公开 Controller 具备 springdoc 注解。
     */
    @Test
    void declaresSpringdocAnnotations() {
        assert PublicChannelController.class.isAnnotationPresent(Tag.class);
        for (var method : PublicChannelController.class.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                assert method.isAnnotationPresent(Operation.class);
            }
        }
    }

    /**
     * 创建已完成的测试 SSE。
     *
     * @param runId 运行主键
     * @return SSE 发送器
     */
    private SseEmitter completedEmitter(long runId) throws Exception {
        SseEmitter emitter = new SseEmitter();
        emitter.send(SseEmitter.event()
                .name("run_started")
                .data(Map.of("eventType", "run_started", "runId", runId)));
        emitter.complete();
        return emitter;
    }

    /**
     * 创建公开渠道视图。
     *
     * @return 公开渠道视图
     */
    private PublicChannelView channel() {
        return new PublicChannelView(
                "web-key",
                "官网咨询",
                "WEB",
                3L,
                "客服助手",
                "回答产品问题",
                "你好",
                List.of("如何退款？"),
                "ANONYMOUS");
    }

    /**
     * 创建公开会话视图。
     *
     * @return 公开会话视图
     */
    private PublicConversationView conversation() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new PublicConversationView(
                44L,
                "web-key",
                3L,
                "客服助手",
                2L,
                "新对话",
                "session-token",
                now.plusMinutes(30),
                "你好",
                List.of("如何退款？"),
                List.of(),
                now,
                now);
    }

    /**
     * 创建公开反馈响应。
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
}
