package com.haozgpt.module.system.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.service.OpenApiKeyService;
import com.haozgpt.module.system.service.OpenApiKeyService.ApiKeyPage;
import com.haozgpt.module.system.service.OpenApiKeyService.ApiKeyView;
import com.haozgpt.module.system.service.OpenApiKeyService.CreatedApiKeyView;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OpenApiKeyControllerTest {

    @Mock
    private OpenApiKeyService service;

    private MockMvc mockMvc;

    /**
     * 创建只包含平台 Key 接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new OpenApiKeyController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证平台 Key 分页、创建、更新、重置和撤销接口契约。
     */
    @Test
    void managesOpenApiKeysThroughAdminApi() throws Exception {
        ApiKeyView view = view();
        when(service.list(1, 20, null, null)).thenReturn(
                new ApiKeyPage(1, 20, 1L, 1L, List.of(view)));
        when(service.get(7L)).thenReturn(view);
        when(service.create(any())).thenReturn(created());
        when(service.update(any(Long.class), any())).thenReturn(view);
        when(service.reset(7L)).thenReturn(created());

        mockMvc.perform(get("/api/admin/v1/open-platform/api-keys"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].prefix").value("hzg_platform"));
        mockMvc.perform(get("/api/admin/v1/open-platform/api-keys/7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scopes[0]").value("AGENT_CHAT"));

        String request = """
                {
                  "name":"业务系统",
                  "scopes":["AGENT_CHAT"],
                  "agentIds":[3],
                  "knowledgeBaseIds":[],
                  "rateLimitPerMinute":60,
                  "dailyQuota":1000,
                  "ipAllowlist":["127.0.0.1/32"],
                  "expiresAt":"2026-09-20T08:00:00Z",
                  "status":"ACTIVE"
                }
                """;
        mockMvc.perform(post("/api/admin/v1/open-platform/api-keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.apiKey").value("hzg_platform_secret"));
        mockMvc.perform(put("/api/admin/v1/open-platform/api-keys/7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        mockMvc.perform(post("/api/admin/v1/open-platform/api-keys/7/reset"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.apiKey").value("hzg_platform_secret"));
        mockMvc.perform(delete("/api/admin/v1/open-platform/api-keys/7"))
                .andExpect(status().isNoContent());

        verify(service).revoke(7L);
    }

    /**
     * 创建控制器测试使用的平台 Key 视图。
     *
     * @return Key 视图
     */
    private ApiKeyView view() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new ApiKeyView(
                7L,
                "业务系统",
                "hzg_platform",
                Set.of(OpenApiScope.AGENT_CHAT),
                Set.of(3L),
                Set.of(),
                60,
                1000,
                List.of("127.0.0.1/32"),
                "ACTIVE",
                OffsetDateTime.parse("2026-09-20T08:00:00Z"),
                null,
                false,
                now,
                now,
                null);
    }

    /**
     * 创建控制器测试使用的一次性明文结果。
     *
     * @return Key 创建结果
     */
    private CreatedApiKeyView created() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new CreatedApiKeyView(
                7L,
                "业务系统",
                "hzg_platform",
                Set.of(OpenApiScope.AGENT_CHAT),
                Set.of(3L),
                Set.of(),
                60,
                1000,
                List.of("127.0.0.1/32"),
                "ACTIVE",
                OffsetDateTime.parse("2026-09-20T08:00:00Z"),
                now,
                "hzg_platform_secret");
    }
}
