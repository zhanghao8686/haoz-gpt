package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.repository.OpenApiKeyRepository;
import com.haozgpt.module.system.repository.OpenApiKeyRepository.ApiKeyRecord;
import com.haozgpt.module.system.repository.OpenApiUsageRepository;
import com.haozgpt.web.error.HaozGptProblemException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class OpenApiAuthorizationService implements OpenApiAuthorizationApi {

    private static final TypeReference<List<String>> STRING_LIST_TYPE =
            new TypeReference<>() {
            };

    private final OpenApiKeyRepository keyRepository;
    private final OpenApiUsageRepository usageRepository;
    private final ObjectMapper objectMapper;

    /**
     * 创建开放 API 认证服务。
     *
     * @param keyRepository Key 仓储
     * @param usageRepository 额度仓储
     * @param objectMapper JSON 编解码器
     */
    public OpenApiAuthorizationService(
            OpenApiKeyRepository keyRepository,
            OpenApiUsageRepository usageRepository,
            ObjectMapper objectMapper) {
        this.keyRepository = keyRepository;
        this.usageRepository = usageRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * 校验 Bearer Key、状态、过期、IP 和额度。
     *
     * @param authorization Authorization 请求头
     * @param clientIp 客户端 IP
     * @return 认证上下文
     */
    @Override
    public OpenApiRequestContext authenticateAndConsume(
            String authorization,
            String clientIp) {
        String plaintext = bearerToken(authorization);
        if (plaintext.length() < 12) {
            throw invalidCredentials();
        }
        String prefix = plaintext.substring(0, 12);
        String actualDigest = digest(plaintext);
        ApiKeyRecord record = keyRepository.findCandidatesByPrefix(prefix)
                .stream()
                .filter(candidate -> constantTimeEquals(
                        candidate.keyDigest(), actualDigest))
                .findFirst()
                .orElseThrow(this::invalidCredentials);
        validateAvailable(record);
        List<String> allowlist = readStrings(record.ipAllowlistJson());
        if (!allowlist.isEmpty()
                && (clientIp == null
                || allowlist.stream().noneMatch(rule ->
                        OpenApiIpRules.matches(clientIp.trim(), rule)))) {
            throw forbidden(
                    "open-api-ip-rejected",
                    "当前 IP 不在 API Key 白名单中");
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (!usageRepository.consumeRequest(
                record.id(),
                record.rateLimitPerMinute(),
                record.dailyQuota(),
                now)) {
            throw new HaozGptProblemException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "open-api-quota-exceeded",
                    "开放 API 额度已用尽",
                    "当前 API Key 已达到请求额度");
        }
        keyRepository.updateLastUsedAt(record.id());
        return toContext(record);
    }

    /**
     * 校验当前开放请求的 Scope 和资源范围。
     *
     * @param request HTTP 请求
     * @param requiredScope 要求的 Scope
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @return 认证上下文
     */
    @Override
    public OpenApiRequestContext authorize(
            HttpServletRequest request,
            OpenApiScope requiredScope,
            OpenApiResourceType resourceType,
            Long resourceId) {
        Object existing = request.getAttribute(REQUEST_CONTEXT_ATTRIBUTE);
        OpenApiRequestContext context;
        if (existing instanceof OpenApiRequestContext requestContext) {
            context = requestContext;
        } else {
            context = authenticateAndConsume(
                    request.getHeader(HttpHeaders.AUTHORIZATION),
                    request.getRemoteAddr());
            request.setAttribute(REQUEST_CONTEXT_ATTRIBUTE, context);
        }
        if (requiredScope == null || !context.scopes().contains(requiredScope)) {
            throw forbidden(
                    "open-api-scope-denied",
                    "当前 API Key 缺少所需 Scope");
        }
        validateResource(context, resourceType, resourceId);
        return context;
    }

    /**
     * 校验 Key 状态和过期时间。
     *
     * @param record Key 记录
     */
    private void validateAvailable(ApiKeyRecord record) {
        if (!"ACTIVE".equals(record.status())
                || (record.expiresAt() != null
                && !record.expiresAt().isAfter(
                        OffsetDateTime.now(ZoneOffset.UTC)))) {
            throw invalidCredentials();
        }
    }

    /**
     * 校验 Agent 或知识库资源范围。
     *
     * @param context 认证上下文
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     */
    private void validateResource(
            OpenApiRequestContext context,
            OpenApiResourceType resourceType,
            Long resourceId) {
        if (resourceType == null || resourceType == OpenApiResourceType.NONE) {
            return;
        }
        if (resourceId == null || resourceId <= 0) {
            throw forbidden(
                    "open-api-resource-denied",
                    "开放 API 资源范围无效");
        }
        if (!context.allowsResource(resourceType, resourceId)) {
            throw forbidden(
                    "open-api-resource-denied",
                    "当前 API Key 无权访问该资源");
        }
    }

    /**
     * 把 Key 记录转换为不可变认证上下文。
     *
     * @param record Key 记录
     * @return 认证上下文
     */
    private OpenApiRequestContext toContext(ApiKeyRecord record) {
        try {
            JsonNode resources = objectMapper.readTree(record.resourceScopeJson());
            return new OpenApiRequestContext(
                    record.id(),
                    record.keyPrefix(),
                    readScopes(record.scopesJson()),
                    readIds(resources.get("agentIds")),
                    readIds(resources.get("knowledgeBaseIds")),
                    record.legacyAgentTokenId());
        } catch (Exception exception) {
            throw invalidCredentials();
        }
    }

    /**
     * 读取 Scope 集合。
     *
     * @param json Scope JSON
     * @return Scope 集合
     */
    private Set<OpenApiScope> readScopes(String json) {
        return readStrings(json).stream()
                .map(OpenApiScope::valueOf)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /**
     * 读取字符串数组。
     *
     * @param json JSON 文本
     * @return 字符串列表
     */
    private List<String> readStrings(String json) {
        try {
            return List.copyOf(objectMapper.readValue(json, STRING_LIST_TYPE));
        } catch (JacksonException exception) {
            throw invalidCredentials();
        }
    }

    /**
     * 读取正整数资源主键。
     *
     * @param node JSON 数组
     * @return 主键集合
     */
    private Set<Long> readIds(JsonNode node) {
        if (node == null || !node.isArray()) {
            return Set.of();
        }
        Set<Long> ids = new LinkedHashSet<>();
        node.forEach(item -> {
            long id = item.asLong();
            if (id <= 0) {
                throw invalidCredentials();
            }
            ids.add(id);
        });
        return Set.copyOf(ids);
    }

    /**
     * 解析严格 Bearer 请求头。
     *
     * @param authorization Authorization 请求头
     * @return Key 明文
     */
    private String bearerToken(String authorization) {
        if (authorization == null
                || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                || authorization.substring(7).isBlank()) {
            throw invalidCredentials();
        }
        return authorization.substring(7).trim();
    }

    /**
     * 计算 Key SHA-256 摘要。
     *
     * @param value Key 明文
     * @return 十六进制摘要
     */
    private String digest(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", exception);
        }
    }

    /**
     * 使用常量时间比较摘要。
     *
     * @param expected 数据库摘要
     * @param actual 当前摘要
     * @return 是否相同
     */
    private boolean constantTimeEquals(
            String expected,
            String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * 创建不泄露 Key 状态的认证错误。
     *
     * @return 认证错误
     */
    private HaozGptProblemException invalidCredentials() {
        return new HaozGptProblemException(
                HttpStatus.UNAUTHORIZED,
                "open-api-key-invalid",
                "开放 API 认证失败",
                "API Key 无效、已停用、已撤销或已过期");
    }

    /**
     * 创建开放权限错误。
     *
     * @param type 稳定错误类型
     * @param detail 错误说明
     * @return 权限错误
     */
    private HaozGptProblemException forbidden(
            String type,
            String detail) {
        return new HaozGptProblemException(
                HttpStatus.FORBIDDEN,
                type,
                "开放 API 权限不足",
                detail);
    }
}
