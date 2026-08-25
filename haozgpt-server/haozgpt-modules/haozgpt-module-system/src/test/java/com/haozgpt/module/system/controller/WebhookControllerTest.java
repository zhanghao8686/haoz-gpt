package com.haozgpt.module.system.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.service.WebhookService;
import com.haozgpt.module.system.service.WebhookService.CreatedWebhookView;
import com.haozgpt.module.system.service.WebhookService.WebhookDeliveryPage;
import com.haozgpt.module.system.service.WebhookService.WebhookDeliveryView;
import com.haozgpt.module.system.service.WebhookService.WebhookPage;
import com.haozgpt.module.system.service.WebhookService.WebhookView;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class WebhookControllerTest {

    @Mock
    private WebhookService service;

    @Mock
    private OpenApiAuthorizationApi authorizationApi;

    private MockMvc adminMockMvc;
    private MockMvc openMockMvc;

    /**
     * 创建管理端和开放端 Webhook MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        adminMockMvc = MockMvcBuilders
                .standaloneSetup(new WebhookController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
        openMockMvc = MockMvcBuilders
                .standaloneSetup(new OpenWebhookController(
                        service,
                        authorizationApi))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证管理端订阅 CRUD、测试发送和投递重试契约。
     */
    @Test
    void managesWebhookSubscriptionsAndDeliveries() throws Exception {
        when(service.list(1, 20, null, null)).thenReturn(
                new WebhookPage(
                        1,
                        20,
                        1,
                        1,
                        List.of(webhook())));
        when(service.create(any())).thenReturn(createdWebhook());
        when(service.update(any(Long.class), any()))
                .thenReturn(webhook());
        when(service.enqueueTest(11L)).thenReturn(delivery("PENDING"));
        when(service.listDeliveries(
                        1,
                        20,
                        null,
                        11L,
                        "FAILED"))
                .thenReturn(new WebhookDeliveryPage(
                        1,
                        20,
                        1,
                        1,
                        List.of(delivery("FAILED"))));
        when(service.retryDelivery(21L))
                .thenReturn(delivery("PENDING"));

        adminMockMvc.perform(get(
                        "/api/admin/v1/open-platform/webhooks"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(11))
                .andExpect(content().string(
                        org.hamcrest.Matchers.not(
                                org.hamcrest.Matchers.containsString(
                                        "encrypted-secret"))));
        String request = """
                {
                  "apiKeyId":7,
                  "name":"订单通知",
                  "callbackUrl":"https://hooks.example.com/haozgpt",
                  "eventTypes":["agent.run.completed"],
                  "allowedHosts":["hooks.example.com"],
                  "status":"ENABLED"
                }
                """;
        adminMockMvc.perform(post(
                        "/api/admin/v1/open-platform/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.signingSecret")
                        .value("whsec_once"));
        adminMockMvc.perform(put(
                        "/api/admin/v1/open-platform/webhooks/11")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ENABLED"))
                .andExpect(content().string(
                        org.hamcrest.Matchers.not(
                                org.hamcrest.Matchers.containsString(
                                        "signingSecret"))));
        adminMockMvc.perform(post(
                        "/api/admin/v1/open-platform/webhooks/11/test"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"));
        adminMockMvc.perform(get(
                        "/api/admin/v1/open-platform/webhooks/deliveries")
                        .param("subscriptionId", "11")
                        .param("status", "FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].httpStatus").value(500));
        adminMockMvc.perform(post(
                        "/api/admin/v1/open-platform/webhooks"
                                + "/deliveries/21/retry"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"));
        adminMockMvc.perform(delete(
                        "/api/admin/v1/open-platform/webhooks/11"))
                .andExpect(status().isNoContent());

        verify(service).delete(11L);
    }

    /**
     * 验证开放 Key 只能按自身主键查询 Webhook 投递。
     */
    @Test
    void listsDeliveriesForCurrentOpenApiKey() throws Exception {
        OpenApiRequestContext context = new OpenApiRequestContext(
                7L,
                "hzg_prefix",
                Set.of(OpenApiScope.WEBHOOK_READ),
                Set.of(),
                Set.of(),
                null);
        when(authorizationApi.authorize(
                        any(),
                        org.mockito.ArgumentMatchers.eq(
                                OpenApiScope.WEBHOOK_READ),
                        org.mockito.ArgumentMatchers.eq(
                                OpenApiAuthorizationApi.OpenApiResourceType.NONE),
                        org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(context);
        when(service.listDeliveries(
                        1,
                        20,
                        7L,
                        null,
                        null))
                .thenReturn(new WebhookDeliveryPage(
                        1,
                        20,
                        1,
                        1,
                        List.of(delivery("FAILED"))));

        openMockMvc.perform(get(
                        "/api/open/v1/webhooks/deliveries"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].eventId")
                        .value("event-1"));
    }

    /**
     * 创建控制器测试使用的订阅视图。
     *
     * @return Webhook 订阅
     */
    private WebhookView webhook() {
        OffsetDateTime now =
                OffsetDateTime.of(2026, 8, 20, 8, 0, 0, 0, ZoneOffset.UTC);
        return new WebhookView(
                11L,
                7L,
                "订单通知",
                "https://hooks.example.com/haozgpt",
                Set.of("agent.run.completed"),
                Set.of("hooks.example.com"),
                "ENABLED",
                now,
                now);
    }

    /**
     * 创建控制器测试使用的一次性密钥结果。
     *
     * @return Webhook 创建结果
     */
    private CreatedWebhookView createdWebhook() {
        WebhookView view = webhook();
        return new CreatedWebhookView(
                view.id(),
                view.apiKeyId(),
                view.name(),
                view.callbackUrl(),
                view.eventTypes(),
                view.allowedHosts(),
                view.status(),
                view.createdAt(),
                view.updatedAt(),
                "whsec_once");
    }

    /**
     * 创建控制器测试使用的投递视图。
     *
     * @param status 投递状态
     * @return Webhook 投递
     */
    private WebhookDeliveryView delivery(String status) {
        OffsetDateTime now =
                OffsetDateTime.of(2026, 8, 20, 8, 0, 0, 0, ZoneOffset.UTC);
        return new WebhookDeliveryView(
                21L,
                11L,
                "event-1",
                "agent.run.completed",
                status,
                "FAILED".equals(status) ? 3 : 0,
                now,
                "FAILED".equals(status) ? 500 : null,
                "FAILED".equals(status)
                        ? "webhook-http-status-500"
                        : null,
                null,
                now,
                now);
    }
}
