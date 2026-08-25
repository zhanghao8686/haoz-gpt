package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.api.OpenApiKeyManagementApi;
import com.haozgpt.module.system.repository.OpenApiKeyRepository;
import com.haozgpt.module.system.repository.OpenApiKeyRepository.ApiKeyPageRecord;
import com.haozgpt.module.system.repository.OpenApiKeyRepository.ApiKeyQuery;
import com.haozgpt.module.system.repository.OpenApiKeyRepository.ApiKeyRecord;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.web.error.HaozGptProblemException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class OpenApiKeyService implements OpenApiKeyManagementApi {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final TypeReference<List<String>> STRING_LIST_TYPE =
            new TypeReference<>() {
            };

    private final OpenApiKeyRepository repository;
    private final CurrentAdministratorApi currentAdministratorApi;
    private final ObjectMapper objectMapper;
    private final OperateLogRecorder operateLogRecorder;

    /**
     * 创建平台 API Key 服务。
     *
     * @param repository Key 仓储
     * @param currentAdministratorApi 当前管理员 API
     * @param objectMapper JSON 编解码器
     * @param operateLogRecorder 操作日志记录器
     */
    public OpenApiKeyService(
            OpenApiKeyRepository repository,
            CurrentAdministratorApi currentAdministratorApi,
            ObjectMapper objectMapper,
            OperateLogRecorder operateLogRecorder) {
        this.repository = repository;
        this.currentAdministratorApi = currentAdministratorApi;
        this.objectMapper = objectMapper;
        this.operateLogRecorder = operateLogRecorder;
    }

    /**
     * 分页查询平台 API Key，不返回摘要或明文。
     *
     * @param page 页码
     * @param size 每页数量
     * @param keyword 名称关键字
     * @param status Key 状态
     * @return Key 分页
     */
    public ApiKeyPage list(
            int page,
            int size,
            String keyword,
            String status) {
        if (page < 1 || size < 1 || size > 100) {
            throw invalid("分页参数无效");
        }
        String normalizedStatus = status == null || status.isBlank()
                ? null
                : normalizeQueryStatus(status);
        ApiKeyPageRecord result = repository.findPage(new ApiKeyQuery(
                page,
                size,
                blankToNull(keyword),
                normalizedStatus));
        long totalPages = result.total() == 0
                ? 0
                : (result.total() + size - 1) / size;
        return new ApiKeyPage(
                page,
                size,
                result.total(),
                totalPages,
                result.items().stream().map(this::toView).toList());
    }

    /**
     * 查询平台 API Key 详情。
     *
     * @param apiKeyId Key 主键
     * @return Key 详情
     */
    public ApiKeyView get(long apiKeyId) {
        return toView(requireKey(apiKeyId));
    }

    /**
     * 创建平台 API Key，明文仅在本次结果返回。
     *
     * @param command Key 配置
     * @return 新 Key
     */
    @Transactional
    public CreatedApiKeyView create(ApiKeyCommand command) {
        NormalizedCommand normalized = normalize(command);
        GeneratedKey generated = generateKey();
        ApiKeyRecord record = new ApiKeyRecord(
                null,
                normalized.name(),
                generated.prefix(),
                generated.digest(),
                writeJson(normalized.scopes().stream()
                        .map(Enum::name)
                        .sorted()
                        .toList()),
                writeResourceScope(
                        normalized.agentIds(),
                        normalized.knowledgeBaseIds()),
                normalized.rateLimitPerMinute(),
                normalized.dailyQuota(),
                writeJson(normalized.ipAllowlist()),
                normalized.status(),
                normalized.expiresAt(),
                null,
                null,
                currentAdministratorApi.currentAdministratorId(),
                null,
                null,
                null);
        try {
            ApiKeyRecord created = repository.create(record);
            operateLogRecorder.recordSuccess(
                    "OPEN_API_KEY_CREATE",
                    "OPEN_API_KEY",
                    created.id(),
                    auditDetail(created));
            return toCreatedView(created, generated.plaintext());
        } catch (DataIntegrityViolationException exception) {
            throw conflict("API Key 创建冲突，请重试");
        }
    }

    /**
     * 更新平台 API Key 配置，不改变密钥摘要。
     *
     * @param apiKeyId Key 主键
     * @param command Key 配置
     * @return 更新后的 Key
     */
    @Transactional
    public ApiKeyView update(
            long apiKeyId,
            ApiKeyCommand command) {
        ApiKeyRecord existing = requireMutableKey(apiKeyId);
        NormalizedCommand normalized = normalize(command);
        ApiKeyRecord updated = new ApiKeyRecord(
                existing.id(),
                normalized.name(),
                existing.keyPrefix(),
                existing.keyDigest(),
                writeJson(normalized.scopes().stream()
                        .map(Enum::name)
                        .sorted()
                        .toList()),
                writeResourceScope(
                        normalized.agentIds(),
                        normalized.knowledgeBaseIds()),
                normalized.rateLimitPerMinute(),
                normalized.dailyQuota(),
                writeJson(normalized.ipAllowlist()),
                normalized.status(),
                normalized.expiresAt(),
                existing.lastUsedAt(),
                existing.legacyAgentTokenId(),
                existing.createdByUserId(),
                existing.createdAt(),
                existing.updatedAt(),
                null);
        if (!repository.update(updated)) {
            throw notFound();
        }
        ApiKeyView result = toView(requireKey(apiKeyId));
        operateLogRecorder.recordSuccess(
                "OPEN_API_KEY_UPDATE",
                "OPEN_API_KEY",
                apiKeyId,
                Map.of("status", result.status(), "name", result.name()));
        return result;
    }

    /**
     * 重置平台 API Key，旧明文立即失效。
     *
     * @param apiKeyId Key 主键
     * @return 仅本次包含新明文的 Key
     */
    @Transactional
    public CreatedApiKeyView reset(long apiKeyId) {
        ApiKeyRecord existing = requireMutableKey(apiKeyId);
        GeneratedKey generated = generateKey();
        if (!repository.replaceDigest(
                apiKeyId,
                generated.prefix(),
                generated.digest())) {
            throw conflict("API Key 已被撤销，不能重置");
        }
        operateLogRecorder.recordSuccess(
                "OPEN_API_KEY_RESET",
                "OPEN_API_KEY",
                apiKeyId,
                Map.of("name", existing.name()));
        ApiKeyRecord reset = new ApiKeyRecord(
                existing.id(),
                existing.name(),
                generated.prefix(),
                generated.digest(),
                existing.scopesJson(),
                existing.resourceScopeJson(),
                existing.rateLimitPerMinute(),
                existing.dailyQuota(),
                existing.ipAllowlistJson(),
                existing.status(),
                existing.expiresAt(),
                existing.lastUsedAt(),
                existing.legacyAgentTokenId(),
                existing.createdByUserId(),
                existing.createdAt(),
                existing.updatedAt(),
                existing.revokedAt());
        return toCreatedView(reset, generated.plaintext());
    }

    /**
     * 撤销平台 API Key。
     *
     * @param apiKeyId Key 主键
     */
    @Transactional
    public void revoke(long apiKeyId) {
        ApiKeyRecord existing = requireMutableKey(apiKeyId);
        if (!repository.revoke(apiKeyId)) {
            throw conflict("API Key 已经撤销");
        }
        operateLogRecorder.recordSuccess(
                "OPEN_API_KEY_REVOKE",
                "OPEN_API_KEY",
                apiKeyId,
                Map.of("name", existing.name()));
    }

    /**
     * 为兼容入口创建单 Agent 问答平台 Key。
     *
     * @param agentId Agent 主键
     * @param name Key 名称
     * @return 新平台 Key
     */
    @Override
    public CreatedAgentApiKey createAgentChatKey(
            long agentId,
            String name) {
        if (agentId <= 0) {
            throw invalid("Agent 主键必须为正整数");
        }
        CreatedApiKeyView created = create(new ApiKeyCommand(
                name,
                Set.of(OpenApiScope.AGENT_CHAT),
                Set.of(agentId),
                Set.of(),
                null,
                null,
                List.of(),
                null,
                "ACTIVE"));
        return new CreatedAgentApiKey(
                created.id(),
                agentId,
                created.name(),
                created.prefix(),
                created.status(),
                created.createdAt().toInstant(),
                created.apiKey());
    }

    /**
     * 查询一个 Agent 对应的平台 Key。
     *
     * @param agentId Agent 主键
     * @return Agent 平台 Key
     */
    @Override
    public List<AgentApiKeyView> listAgentChatKeys(long agentId) {
        return repository.findAgentChatKeys(agentId).stream()
                .map(record -> new AgentApiKeyView(
                        record.id(),
                        agentId,
                        record.name(),
                        record.keyPrefix(),
                        record.status(),
                        record.createdAt().toInstant(),
                        record.revokedAt() == null
                                ? null
                                : record.revokedAt().toInstant()))
                .toList();
    }

    /**
     * 撤销一个 Agent 对应的平台 Key。
     *
     * @param agentId Agent 主键
     * @param apiKeyId 平台 Key 主键
     */
    @Override
    public void revokeAgentChatKey(long agentId, long apiKeyId) {
        if (!repository.belongsToAgent(apiKeyId, agentId)) {
            throw notFound();
        }
        revoke(apiKeyId);
    }

    /**
     * 校验并规范化管理端输入。
     *
     * @param command Key 命令
     * @return 规范化命令
     */
    private NormalizedCommand normalize(ApiKeyCommand command) {
        if (command == null
                || command.name() == null
                || command.name().isBlank()
                || command.name().trim().length() > 100) {
            throw invalid("API Key 名称不能为空且不能超过 100 个字符");
        }
        if (command.scopes() == null || command.scopes().isEmpty()) {
            throw invalid("API Key 至少需要一个 Scope");
        }
        Set<Long> agentIds = positiveIds(command.agentIds(), "Agent");
        Set<Long> knowledgeBaseIds =
                positiveIds(command.knowledgeBaseIds(), "知识库");
        if (command.rateLimitPerMinute() != null
                && command.rateLimitPerMinute() <= 0) {
            throw invalid("每分钟限流必须为正整数");
        }
        if (command.dailyQuota() != null && command.dailyQuota() <= 0) {
            throw invalid("每日额度必须为正整数");
        }
        OffsetDateTime expiresAt = command.expiresAt();
        if (expiresAt != null
                && !expiresAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC))) {
            throw invalid("过期时间必须晚于当前时间");
        }
        List<String> ipAllowlist = command.ipAllowlist() == null
                ? List.of()
                : command.ipAllowlist().stream()
                        .map(this::normalizeIpRule)
                        .distinct()
                        .toList();
        return new NormalizedCommand(
                command.name().trim(),
                Set.copyOf(command.scopes()),
                agentIds,
                knowledgeBaseIds,
                command.rateLimitPerMinute(),
                command.dailyQuota(),
                ipAllowlist,
                expiresAt,
                normalizeMutableStatus(command.status()));
    }

    /**
     * 校验资源主键集合。
     *
     * @param source 原始主键
     * @param label 资源名称
     * @return 去重后的正整数主键
     */
    private Set<Long> positiveIds(
            Set<Long> source,
            String label) {
        if (source == null) {
            return Set.of();
        }
        if (source.stream().anyMatch(id -> id == null || id <= 0)) {
            throw invalid(label + "资源主键必须为正整数");
        }
        return Set.copyOf(source);
    }

    /**
     * 校验并规范化 IP 白名单规则。
     *
     * @param rule 原始规则
     * @return 规范化规则
     */
    private String normalizeIpRule(String rule) {
        try {
            return OpenApiIpRules.normalize(rule);
        } catch (IllegalArgumentException exception) {
            throw invalid(exception.getMessage());
        }
    }

    /**
     * 生成随机平台 API Key 和摘要。
     *
     * @return 新 Key
     */
    private GeneratedKey generateKey() {
        byte[] random = new byte[32];
        SECURE_RANDOM.nextBytes(random);
        String plaintext = "hzg_"
                + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        return new GeneratedKey(
                plaintext,
                plaintext.substring(0, 12),
                digest(plaintext));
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
     * 写入固定结构资源范围 JSON。
     *
     * @param agentIds Agent 主键
     * @param knowledgeBaseIds 知识库主键
     * @return JSON 文本
     */
    private String writeResourceScope(
            Set<Long> agentIds,
            Set<Long> knowledgeBaseIds) {
        Map<String, Object> resources = new LinkedHashMap<>();
        resources.put(
                "agentIds",
                agentIds.stream().sorted().toList());
        resources.put(
                "knowledgeBaseIds",
                knowledgeBaseIds.stream().sorted().toList());
        return writeJson(resources);
    }

    /**
     * 序列化 JSON。
     *
     * @param value 原始值
     * @return JSON 文本
     */
    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw invalid("API Key 授权配置无法保存");
        }
    }

    /**
     * 把仓储记录转换为管理视图。
     *
     * @param record Key 记录
     * @return Key 视图
     */
    private ApiKeyView toView(ApiKeyRecord record) {
        JsonNode resources = readTree(record.resourceScopeJson());
        return new ApiKeyView(
                record.id(),
                record.name(),
                record.keyPrefix(),
                readScopes(record.scopesJson()),
                readIds(resources.get("agentIds")),
                readIds(resources.get("knowledgeBaseIds")),
                record.rateLimitPerMinute(),
                record.dailyQuota(),
                readStrings(record.ipAllowlistJson()),
                record.status(),
                record.expiresAt(),
                record.lastUsedAt(),
                record.legacyAgentTokenId() != null,
                record.createdAt(),
                record.updatedAt(),
                record.revokedAt());
    }

    /**
     * 把仓储记录转换为一次性明文结果。
     *
     * @param record Key 记录
     * @param plaintext Key 明文
     * @return 创建结果
     */
    private CreatedApiKeyView toCreatedView(
            ApiKeyRecord record,
            String plaintext) {
        ApiKeyView view = toView(record);
        return new CreatedApiKeyView(
                view.id(),
                view.name(),
                view.prefix(),
                view.scopes(),
                view.agentIds(),
                view.knowledgeBaseIds(),
                view.rateLimitPerMinute(),
                view.dailyQuota(),
                view.ipAllowlist(),
                view.status(),
                view.expiresAt(),
                view.createdAt(),
                plaintext);
    }

    /**
     * 读取 Scope JSON。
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
     * 读取字符串数组 JSON。
     *
     * @param json JSON 文本
     * @return 字符串列表
     */
    private List<String> readStrings(String json) {
        try {
            return List.copyOf(objectMapper.readValue(json, STRING_LIST_TYPE));
        } catch (Exception exception) {
            throw new IllegalStateException("数据库中的 API Key 配置无效", exception);
        }
    }

    /**
     * 读取资源主键数组。
     *
     * @param node JSON 节点
     * @return 资源主键
     */
    private Set<Long> readIds(JsonNode node) {
        if (node == null || !node.isArray()) {
            return Set.of();
        }
        Set<Long> ids = new LinkedHashSet<>();
        node.forEach(item -> ids.add(item.asLong()));
        return Set.copyOf(ids);
    }

    /**
     * 读取 JSON 对象。
     *
     * @param json JSON 文本
     * @return JSON 节点
     */
    private JsonNode readTree(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的 API Key 配置无效", exception);
        }
    }

    /**
     * 查询必须存在的平台 Key。
     *
     * @param apiKeyId Key 主键
     * @return Key 记录
     */
    private ApiKeyRecord requireKey(long apiKeyId) {
        return repository.findById(apiKeyId).orElseThrow(this::notFound);
    }

    /**
     * 查询可修改且未撤销的平台 Key。
     *
     * @param apiKeyId Key 主键
     * @return Key 记录
     */
    private ApiKeyRecord requireMutableKey(long apiKeyId) {
        ApiKeyRecord record = requireKey(apiKeyId);
        if ("REVOKED".equals(record.status())) {
            throw conflict("API Key 已经撤销");
        }
        return record;
    }

    /**
     * 生成脱敏操作审计详情。
     *
     * @param record Key 记录
     * @return 审计详情
     */
    private Map<String, Object> auditDetail(ApiKeyRecord record) {
        return Map.of(
                "name", record.name(),
                "prefix", record.keyPrefix(),
                "status", record.status());
    }

    /**
     * 规范化可变状态。
     *
     * @param status 原始状态
     * @return 可变状态
     */
    private String normalizeMutableStatus(String status) {
        String normalized = status == null || status.isBlank()
                ? "ACTIVE"
                : status.trim().toUpperCase(java.util.Locale.ROOT);
        if (!Set.of("ACTIVE", "DISABLED").contains(normalized)) {
            throw invalid("API Key 状态只允许 ACTIVE 或 DISABLED");
        }
        return normalized;
    }

    /**
     * 规范化查询状态。
     *
     * @param status 原始状态
     * @return 查询状态
     */
    private String normalizeQueryStatus(String status) {
        String normalized = status.trim().toUpperCase(java.util.Locale.ROOT);
        if (!Set.of("ACTIVE", "DISABLED", "REVOKED").contains(normalized)) {
            throw invalid("API Key 状态筛选无效");
        }
        return normalized;
    }

    /**
     * 把空文本转换为空值。
     *
     * @param value 原始文本
     * @return 规范化文本
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 创建参数错误。
     *
     * @param detail 错误说明
     * @return 参数错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "open-api-key-invalid",
                "API Key 配置无效",
                detail);
    }

    /**
     * 创建资源不存在错误。
     *
     * @return 资源不存在错误
     */
    private HaozGptProblemException notFound() {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "open-api-key-not-found",
                "API Key 不存在",
                "请求的 API Key 不存在");
    }

    /**
     * 创建状态冲突错误。
     *
     * @param detail 错误说明
     * @return 状态冲突错误
     */
    private HaozGptProblemException conflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "open-api-key-conflict",
                "API Key 操作冲突",
                detail);
    }

    public record ApiKeyCommand(
            String name,
            Set<OpenApiScope> scopes,
            Set<Long> agentIds,
            Set<Long> knowledgeBaseIds,
            Integer rateLimitPerMinute,
            Integer dailyQuota,
            List<String> ipAllowlist,
            OffsetDateTime expiresAt,
            String status) {
    }

    public record ApiKeyView(
            long id,
            String name,
            String prefix,
            Set<OpenApiScope> scopes,
            Set<Long> agentIds,
            Set<Long> knowledgeBaseIds,
            Integer rateLimitPerMinute,
            Integer dailyQuota,
            List<String> ipAllowlist,
            String status,
            OffsetDateTime expiresAt,
            OffsetDateTime lastUsedAt,
            boolean legacy,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            OffsetDateTime revokedAt) {
    }

    public record CreatedApiKeyView(
            long id,
            String name,
            String prefix,
            Set<OpenApiScope> scopes,
            Set<Long> agentIds,
            Set<Long> knowledgeBaseIds,
            Integer rateLimitPerMinute,
            Integer dailyQuota,
            List<String> ipAllowlist,
            String status,
            OffsetDateTime expiresAt,
            OffsetDateTime createdAt,
            String apiKey) {
    }

    public record ApiKeyPage(
            int page,
            int size,
            long total,
            long totalPages,
            List<ApiKeyView> items) {
    }

    private record GeneratedKey(
            String plaintext,
            String prefix,
            String digest) {
    }

    private record NormalizedCommand(
            String name,
            Set<OpenApiScope> scopes,
            Set<Long> agentIds,
            Set<Long> knowledgeBaseIds,
            Integer rateLimitPerMinute,
            Integer dailyQuota,
            List<String> ipAllowlist,
            OffsetDateTime expiresAt,
            String status) {
    }
}
