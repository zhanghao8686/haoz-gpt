package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiResourceType;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.repository.OpenApiKeyRepository;
import com.haozgpt.module.system.repository.OpenApiKeyRepository.ApiKeyRecord;
import com.haozgpt.module.system.repository.OpenApiUsageRepository;
import com.haozgpt.web.error.HaozGptProblemException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class OpenApiAuthorizationServiceTest {

    private static final String TOKEN = "hzg_abcdefghijklmnopqrstuvwxyz0123456789";

    @Mock
    private OpenApiKeyRepository keyRepository;

    @Mock
    private OpenApiUsageRepository usageRepository;

    private OpenApiAuthorizationService service;

    /**
     * 创建开放认证服务测试对象。
     */
    @BeforeEach
    void setUp() {
        service = new OpenApiAuthorizationService(
                keyRepository,
                usageRepository,
                new ObjectMapper());
    }

    /**
     * 验证合法 Key 通过摘要、Scope、资源、IP 和额度校验。
     */
    @Test
    void authorizesScopedAgentRequest() {
        when(keyRepository.findCandidatesByPrefix(TOKEN.substring(0, 12)))
                .thenReturn(List.of(record(
                        "ACTIVE",
                        "[\"AGENT_CHAT\"]",
                        "{\"agentIds\":[3]}",
                        "[\"127.0.0.0/8\"]",
                        OffsetDateTime.now(ZoneOffset.UTC).plusDays(1))));
        when(usageRepository.consumeRequest(
                        org.mockito.ArgumentMatchers.eq(7L),
                        org.mockito.ArgumentMatchers.eq(60),
                        org.mockito.ArgumentMatchers.eq(1000),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(true);
        MockHttpServletRequest request = request("127.0.0.1");

        var context = service.authorize(
                request,
                OpenApiScope.AGENT_CHAT,
                OpenApiResourceType.AGENT,
                3L);

        assertThat(context.apiKeyId()).isEqualTo(7L);
        assertThat(context.scopes()).containsExactly(OpenApiScope.AGENT_CHAT);
        verify(keyRepository).updateLastUsedAt(7L);
    }

    /**
     * 验证空资源集合表示不限制 Agent 和知识库主键。
     */
    @Test
    void allowsAllResourcesWhenResourceScopeIsEmpty() {
        when(keyRepository.findCandidatesByPrefix(TOKEN.substring(0, 12)))
                .thenReturn(List.of(record(
                        "ACTIVE",
                        "[\"AGENT_CHAT\",\"KNOWLEDGE_READ\"]",
                        "{\"agentIds\":[],\"knowledgeBaseIds\":[]}",
                        "[]",
                        OffsetDateTime.now(ZoneOffset.UTC).plusDays(1))));
        when(usageRepository.consumeRequest(
                        org.mockito.ArgumentMatchers.eq(7L),
                        org.mockito.ArgumentMatchers.eq(60),
                        org.mockito.ArgumentMatchers.eq(1000),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(true);
        MockHttpServletRequest request = request("127.0.0.1");

        service.authorize(
                request,
                OpenApiScope.AGENT_CHAT,
                OpenApiResourceType.AGENT,
                3L);
        service.authorize(
                request,
                OpenApiScope.KNOWLEDGE_READ,
                OpenApiResourceType.KNOWLEDGE_BASE,
                9L);

        verify(keyRepository).updateLastUsedAt(7L);
    }

    /**
     * 验证 Scope、资源、IP、状态、过期和额度拒绝使用稳定状态码。
     */
    @Test
    void rejectsUnauthorizedRequestsBeforeBusinessExecution() {
        when(keyRepository.findCandidatesByPrefix(TOKEN.substring(0, 12)))
                .thenReturn(List.of(record(
                        "ACTIVE",
                        "[\"KNOWLEDGE_READ\"]",
                        "{\"agentIds\":[8]}",
                        "[\"10.0.0.0/8\"]",
                        OffsetDateTime.now(ZoneOffset.UTC).plusDays(1))));
        when(usageRepository.consumeRequest(
                        org.mockito.ArgumentMatchers.eq(7L),
                        org.mockito.ArgumentMatchers.eq(60),
                        org.mockito.ArgumentMatchers.eq(1000),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(true);

        assertProblem(
                () -> service.authorize(
                        request("127.0.0.1"),
                        OpenApiScope.AGENT_CHAT,
                        OpenApiResourceType.AGENT,
                        3L),
                403);

        when(keyRepository.findCandidatesByPrefix(TOKEN.substring(0, 12)))
                .thenReturn(List.of(record(
                        "ACTIVE",
                        "[\"AGENT_CHAT\"]",
                        "{\"agentIds\":[8]}",
                        "[]",
                        OffsetDateTime.now(ZoneOffset.UTC).plusDays(1))));
        assertProblem(
                () -> service.authorize(
                        request("127.0.0.1"),
                        OpenApiScope.AGENT_CHAT,
                        OpenApiResourceType.AGENT,
                        3L),
                403);

        when(keyRepository.findCandidatesByPrefix(TOKEN.substring(0, 12)))
                .thenReturn(List.of(record(
                        "DISABLED",
                        "[\"AGENT_CHAT\"]",
                        "{\"agentIds\":[3]}",
                        "[]",
                        OffsetDateTime.now(ZoneOffset.UTC).plusDays(1))));
        assertProblem(
                () -> service.authorize(
                        request("127.0.0.1"),
                        OpenApiScope.AGENT_CHAT,
                        OpenApiResourceType.AGENT,
                        3L),
                401);
    }

    /**
     * 验证额度耗尽返回 429。
     */
    @Test
    void rejectsRequestWhenQuotaIsExhausted() {
        when(keyRepository.findCandidatesByPrefix(TOKEN.substring(0, 12)))
                .thenReturn(List.of(record(
                        "ACTIVE",
                        "[\"AGENT_CHAT\"]",
                        "{\"agentIds\":[3]}",
                        "[]",
                        OffsetDateTime.now(ZoneOffset.UTC).plusDays(1))));
        when(usageRepository.consumeRequest(
                        org.mockito.ArgumentMatchers.eq(7L),
                        org.mockito.ArgumentMatchers.eq(60),
                        org.mockito.ArgumentMatchers.eq(1000),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(false);

        assertProblem(
                () -> service.authorize(
                        request("127.0.0.1"),
                        OpenApiScope.AGENT_CHAT,
                        OpenApiResourceType.AGENT,
                        3L),
                429);
    }

    /**
     * 验证已过期或已撤销的 Key 在占用额度前被拒绝。
     */
    @Test
    void rejectsExpiredAndRevokedKeysBeforeConsumingQuota() {
        when(keyRepository.findCandidatesByPrefix(TOKEN.substring(0, 12)))
                .thenReturn(
                        List.of(record(
                                "ACTIVE",
                                "[\"AGENT_CHAT\"]",
                                "{\"agentIds\":[3]}",
                                "[]",
                                OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1))),
                        List.of(record(
                                "REVOKED",
                                "[\"AGENT_CHAT\"]",
                                "{\"agentIds\":[3]}",
                                "[]",
                                null)));

        assertProblem(
                () -> service.authorize(
                        request("127.0.0.1"),
                        OpenApiScope.AGENT_CHAT,
                        OpenApiResourceType.AGENT,
                        3L),
                401);
        assertProblem(
                () -> service.authorize(
                        request("127.0.0.1"),
                        OpenApiScope.AGENT_CHAT,
                        OpenApiResourceType.AGENT,
                        3L),
                401);

        verifyNoInteractions(usageRepository);
    }

    /**
     * 创建携带 Bearer Key 的模拟请求。
     *
     * @param clientIp 客户端 IP
     * @return HTTP 请求
     */
    private MockHttpServletRequest request(String clientIp) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(clientIp);
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN);
        return request;
    }

    /**
     * 创建认证测试使用的平台 Key 记录。
     *
     * @param status Key 状态
     * @param scopes Scope JSON
     * @param resources 资源 JSON
     * @param allowlist IP 白名单 JSON
     * @param expiresAt 过期时间
     * @return Key 记录
     */
    private ApiKeyRecord record(
            String status,
            String scopes,
            String resources,
            String allowlist,
            OffsetDateTime expiresAt) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        return new ApiKeyRecord(
                7L,
                "测试 Key",
                TOKEN.substring(0, 12),
                digest(TOKEN),
                scopes,
                resources,
                60,
                1000,
                allowlist,
                status,
                expiresAt,
                null,
                null,
                9L,
                now,
                now,
                null);
    }

    /**
     * 计算测试 Key 摘要。
     *
     * @param value Key 明文
     * @return SHA-256 摘要
     */
    private String digest(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    /**
     * 断言开放认证失败状态。
     *
     * @param action 待执行认证
     * @param status 预期 HTTP 状态
     */
    private void assertProblem(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, int status) {
        assertThatThrownBy(action)
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(exception -> assertThat(
                                ((HaozGptProblemException) exception).status().value())
                        .isEqualTo(status));
    }
}
