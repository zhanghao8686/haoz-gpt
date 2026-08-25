package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.ChannelRepository;
import com.haozgpt.module.agent.repository.ChannelRepository.ChannelPageQuery;
import com.haozgpt.module.agent.repository.ChannelRepository.ChannelRecord;
import com.haozgpt.module.agent.repository.ChannelRepository.PublicationReference;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolContext;
import com.haozgpt.module.agent.protocol.ChannelProtocolException;
import com.haozgpt.module.agent.protocol.ChannelProtocolRegistry;
import com.haozgpt.module.agent.service.PublicationService.PublishedExecution;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class ChannelService {

    private static final Set<String> CHANNEL_TYPES = Set.of(
            "WEB",
            "H5",
            "EMBED",
            "OPEN_API",
            "WE_COM",
            "DINGTALK",
            "WECHAT_OFFICIAL",
            "WECHAT_MINI_PROGRAM");
    private static final Set<String> ACCESS_POLICIES = Set.of(
            "ANONYMOUS",
            "LIGHT_IDENTITY",
            "API_KEY",
            "SIGNED_CALLBACK");
    private static final Set<String> OFFICIAL_CHANNEL_TYPES = Set.of(
            "WE_COM",
            "DINGTALK",
            "WECHAT_OFFICIAL",
            "WECHAT_MINI_PROGRAM");

    private final ChannelRepository repository;
    private final AgentDraftService agentDraftService;
    private final PublicationService publicationService;
    private final AesGcmCredentialCipher credentialCipher;
    private final ChannelProtocolRegistry protocolRegistry;
    private final OperateLogRecorder operateLogRecorder;
    private final ObjectMapper objectMapper;

    /**
     * 创建渠道服务。
     *
     * @param repository 渠道仓储
     * @param agentDraftService Agent 草稿服务
     * @param publicationService 发布服务
     * @param credentialCipher 凭证加密器
     * @param protocolRegistry 官方协议适配器注册表
     * @param operateLogRecorder 操作日志记录器
     * @param objectMapper JSON 编解码器
     */
    public ChannelService(
            ChannelRepository repository,
            AgentDraftService agentDraftService,
            PublicationService publicationService,
            AesGcmCredentialCipher credentialCipher,
            ChannelProtocolRegistry protocolRegistry,
            OperateLogRecorder operateLogRecorder,
            ObjectMapper objectMapper) {
        this.repository = repository;
        this.agentDraftService = agentDraftService;
        this.publicationService = publicationService;
        this.credentialCipher = credentialCipher;
        this.protocolRegistry = protocolRegistry;
        this.operateLogRecorder = operateLogRecorder;
        this.objectMapper = objectMapper;
    }

    /**
     * 分页查询渠道。
     *
     * @param query 查询条件
     * @return 渠道分页
     */
    public ChannelPage list(ChannelQuery query) {
        String keyword = normalizedOptional(query.keyword(), 100, "渠道名称关键字");
        String channelType = normalizedEnum(
                query.channelType(), CHANNEL_TYPES, "渠道类型", true);
        String status = normalizedEnum(
                query.status(), Set.of("ENABLED", "DISABLED"), "渠道状态", true);
        var page = repository.findPage(new ChannelPageQuery(
                query.page(),
                query.size(),
                keyword,
                query.agentId(),
                channelType,
                status));
        return new ChannelPage(
                query.page(),
                query.size(),
                page.total(),
                (page.total() + query.size() - 1) / query.size(),
                page.records().stream().map(this::toView).toList());
    }

    /**
     * 查询渠道详情。
     *
     * @param channelId 渠道主键
     * @return 渠道详情
     */
    public ChannelView get(long channelId) {
        return toView(requireChannel(channelId));
    }

    /**
     * 创建渠道。
     *
     * @param command 渠道配置
     * @return 新渠道
     */
    @Transactional
    public ChannelView create(ChannelCommand command) {
        ValidatedChannel validated = validate(command, null);
        ChannelRecord created = repository.create(toRecord(
                0L,
                "ch_" + UUID.randomUUID().toString().replace("-", ""),
                validated,
                null,
                null,
                null));
        repository.replaceKnowledgeBaseIds(
                created.id(), validated.knowledgeBaseIds());
        ChannelRecord result = withRuntimePublication(
                repository.findById(created.id()).orElse(created),
                validated.publication());
        operateLogRecorder.recordSuccess(
                "CHANNEL_CREATE",
                "CHANNEL",
                created.id(),
                Map.of(
                        "agentId", created.agentId(),
                        "channelType", created.channelType()));
        return toView(result);
    }

    /**
     * 更新渠道。
     *
     * @param channelId 渠道主键
     * @param command 渠道配置
     * @return 更新后的渠道
     */
    @Transactional
    public ChannelView update(long channelId, ChannelCommand command) {
        ChannelRecord existing = requireChannel(channelId);
        ValidatedChannel validated = validate(command, existing);
        ChannelRecord update = toRecord(
                channelId,
                existing.channelKey(),
                validated,
                existing.createdAt(),
                existing.selfCheckStatus(),
                existing.lastSelfCheckedAt());
        if (!repository.update(update)) {
            throw channelNotFound();
        }
        repository.replaceKnowledgeBaseIds(
                channelId, validated.knowledgeBaseIds());
        operateLogRecorder.recordSuccess(
                "CHANNEL_UPDATE",
                "CHANNEL",
                channelId,
                Map.of("agentId", update.agentId()));
        return toView(withRuntimePublication(
                repository.findById(channelId).orElse(update),
                validated.publication()));
    }

    /**
     * 删除未被会话引用的渠道。
     *
     * @param channelId 渠道主键
     */
    @Transactional
    public void delete(long channelId) {
        requireChannel(channelId);
        if (!repository.delete(channelId)) {
            throw channelNotFound();
        }
        operateLogRecorder.recordSuccess(
                "CHANNEL_DELETE",
                "CHANNEL",
                channelId,
                Map.of());
    }

    /**
     * 执行不泄露凭证的本地渠道自检。
     *
     * @param channelId 渠道主键
     * @return 自检结果
     */
    @Transactional
    public SelfCheckView selfCheck(long channelId) {
        ChannelRecord channel = requireChannel(channelId);
        OffsetDateTime checkedAt = OffsetDateTime.now(ZoneOffset.UTC);
        String error = null;
        try {
            resolvePublication(channel);
            if (OFFICIAL_CHANNEL_TYPES.contains(channel.channelType())) {
                validateOfficialProtocol(
                        channel.channelType(),
                        channel.configSchemaVersion(),
                        readObject(channel.configJson()),
                        channel.encryptedSecret());
            }
        } catch (HaozGptProblemException exception) {
            error = exception.getMessage();
        }
        String status = error == null ? "SUCCEEDED" : "FAILED";
        repository.updateSelfCheck(channelId, status, checkedAt, error);
        return new SelfCheckView(channelId, status, checkedAt, error);
    }

    /**
     * 校验并规范化渠道配置。
     *
     * @param command 渠道命令
     * @param existing 已有渠道
     * @return 规范化配置
     */
    private ValidatedChannel validate(
            ChannelCommand command,
            ChannelRecord existing) {
        if (command == null) {
            throw validation("渠道配置不能为空");
        }
        String name = required(command.name(), 100, "渠道名称");
        String channelType = normalizedEnum(
                command.channelType(), CHANNEL_TYPES, "渠道类型", false);
        String publicationMode = normalizedEnum(
                command.publicationMode(),
                Set.of("CURRENT", "PINNED"),
                "发布模式",
                false);
        String accessPolicy = normalizedEnum(
                command.accessPolicy(), ACCESS_POLICIES, "访问策略", false);
        if (command.rateLimitPerMinute() != null
                && command.rateLimitPerMinute() <= 0) {
            throw validation("每分钟限流必须大于 0");
        }
        if (command.dailyQuota() != null && command.dailyQuota() <= 0) {
            throw validation("每日额度必须大于 0");
        }
        List<String> ipAllowlist = normalizedTextList(
                command.ipAllowlist(), 100, "IP 白名单");
        List<String> domainAllowlist = normalizedTextList(
                command.domainAllowlist(), 253, "域名白名单");
        if ("EMBED".equals(channelType) && domainAllowlist.isEmpty()) {
            throw validation("嵌入渠道必须配置域名白名单");
        }
        if (OFFICIAL_CHANNEL_TYPES.contains(channelType)
                && !"SIGNED_CALLBACK".equals(accessPolicy)) {
            throw validation("官方渠道必须使用签名回调访问策略");
        }
        if (command.configSchemaVersion() <= 0) {
            throw validation("渠道配置结构版本必须大于 0");
        }
        JsonNode config = command.config() == null
                ? objectMapper.createObjectNode()
                : command.config().deepCopy();
        if (!config.isObject()) {
            throw validation("渠道配置必须是 JSON 对象");
        }
        PublishedExecution publication = resolvePublication(
                command.agentId(),
                publicationMode,
                command.publicationId());
        Set<Long> knowledgeBaseIds = new LinkedHashSet<>(
                command.knowledgeBaseIds() == null
                        ? Set.of()
                        : command.knowledgeBaseIds());
        if (knowledgeBaseIds.stream().anyMatch(
                id -> id == null || id <= 0)) {
            throw validation("渠道知识库主键必须为正整数");
        }
        if (!publication.snapshot().knowledgeBaseIds()
                .containsAll(knowledgeBaseIds)) {
            throw new HaozGptProblemException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "channel-knowledge-scope-invalid",
                    "渠道知识库范围无效",
                    "渠道只能使用发布快照已经授权的知识库");
        }
        String encryptedSecret = encryptedSecret(
                command.secret(),
                existing == null ? null : existing.encryptedSecret());
        if (OFFICIAL_CHANNEL_TYPES.contains(channelType)) {
            validateOfficialProtocol(
                    channelType,
                    command.configSchemaVersion(),
                    config,
                    encryptedSecret);
        }
        return new ValidatedChannel(
                name,
                channelType,
                command.agentId(),
                publicationMode,
                command.publicationId(),
                command.enabled() ? "ENABLED" : "DISABLED",
                accessPolicy,
                normalizedOptional(command.welcomeMessage(), 20000, "欢迎语"),
                normalizedOptional(command.fallbackMessage(), 20000, "兜底话术"),
                command.rateLimitPerMinute(),
                command.dailyQuota(),
                ipAllowlist,
                domainAllowlist,
                command.configSchemaVersion(),
                config,
                encryptedSecret,
                knowledgeBaseIds,
                publication);
    }

    /**
     * 解析命令绑定的发布版本。
     *
     * @param agentId Agent 主键
     * @param publicationMode 发布模式
     * @param publicationId 固定发布主键
     * @return 发布执行数据
     */
    private PublishedExecution resolvePublication(
            long agentId,
            String publicationMode,
            Long publicationId) {
        agentDraftService.requireEnabled(agentId);
        if ("CURRENT".equals(publicationMode)) {
            if (publicationId != null) {
                throw validation("跟随当前版本时不能指定固定发布版本");
            }
            return publicationService.resolvePublishedRun(agentId);
        }
        if (publicationId == null) {
            throw validation("固定版本模式必须指定发布版本");
        }
        PublicationReference reference = repository.findPublicationVersion(
                        publicationId, agentId)
                .orElseThrow(() -> validation("固定发布版本不存在或不属于该 Agent"));
        if ("OFFLINE".equals(reference.status())) {
            throw validation("已经下线的发布版本不能绑定渠道");
        }
        return publicationService.resolvePublishedRun(
                agentId, reference.versionNo());
    }

    /**
     * 解析现有渠道实际使用的发布版本。
     *
     * @param channel 渠道记录
     * @return 发布执行数据
     */
    private PublishedExecution resolvePublication(ChannelRecord channel) {
        return resolvePublication(
                channel.agentId(),
                channel.publicationMode(),
                channel.publicationId());
    }

    /**
     * 构造渠道仓储记录。
     *
     * @param id 渠道主键
     * @param channelKey 渠道标识
     * @param validated 已校验配置
     * @param createdAt 创建时间
     * @param selfCheckStatus 自检状态
     * @param lastSelfCheckedAt 最近自检时间
     * @return 渠道记录
     */
    private ChannelRecord toRecord(
            long id,
            String channelKey,
            ValidatedChannel validated,
            OffsetDateTime createdAt,
            String selfCheckStatus,
            OffsetDateTime lastSelfCheckedAt) {
        PublishedExecution publication = validated.publication();
        return new ChannelRecord(
                id,
                channelKey,
                validated.name(),
                validated.channelType(),
                validated.agentId(),
                validated.publicationMode(),
                validated.publicationId(),
                publication.versionNo(),
                null,
                validated.status(),
                validated.accessPolicy(),
                validated.welcomeMessage(),
                validated.fallbackMessage(),
                validated.rateLimitPerMinute(),
                validated.dailyQuota(),
                writeJson(validated.ipAllowlist()),
                writeJson(validated.domainAllowlist()),
                validated.configSchemaVersion(),
                writeJson(validated.config()),
                validated.encryptedSecret(),
                selfCheckStatus == null ? "UNTESTED" : selfCheckStatus,
                lastSelfCheckedAt,
                null,
                validated.knowledgeBaseIds(),
                createdAt,
                null);
    }

    /**
     * 为当前发布模式补充本次校验得到的实际版本。
     *
     * @param channel 渠道记录
     * @param publication 发布执行数据
     * @return 带实际版本的渠道记录
     */
    private ChannelRecord withRuntimePublication(
            ChannelRecord channel,
            PublishedExecution publication) {
        return new ChannelRecord(
                channel.id(),
                channel.channelKey(),
                channel.name(),
                channel.channelType(),
                channel.agentId(),
                channel.publicationMode(),
                channel.publicationId(),
                publication.versionNo(),
                channel.publicationStatus(),
                channel.status(),
                channel.accessPolicy(),
                channel.welcomeMessage(),
                channel.fallbackMessage(),
                channel.rateLimitPerMinute(),
                channel.dailyQuota(),
                channel.ipAllowlistJson(),
                channel.domainAllowlistJson(),
                channel.configSchemaVersion(),
                channel.configJson(),
                channel.encryptedSecret(),
                channel.selfCheckStatus(),
                channel.lastSelfCheckedAt(),
                channel.errorSummary(),
                channel.knowledgeBaseIds(),
                channel.createdAt(),
                channel.updatedAt());
    }

    /**
     * 转换为不含密文的管理视图。
     *
     * @param channel 渠道记录
     * @return 渠道视图
     */
    private ChannelView toView(ChannelRecord channel) {
        Long publicationVersion = channel.publicationVersion();
        if (publicationVersion == null && "CURRENT".equals(channel.publicationMode())) {
            publicationVersion = publicationService.resolvePublishedRun(
                    channel.agentId()).versionNo();
        }
        return new ChannelView(
                channel.id(),
                channel.channelKey(),
                channel.name(),
                channel.channelType(),
                channel.agentId(),
                channel.publicationMode(),
                channel.publicationId(),
                publicationVersion,
                channel.status(),
                channel.accessPolicy(),
                channel.welcomeMessage(),
                channel.fallbackMessage(),
                channel.rateLimitPerMinute(),
                channel.dailyQuota(),
                readStringList(channel.ipAllowlistJson()),
                readStringList(channel.domainAllowlistJson()),
                channel.configSchemaVersion(),
                readObject(channel.configJson()),
                channel.encryptedSecret() != null
                        && !channel.encryptedSecret().isBlank(),
                channel.selfCheckStatus(),
                channel.lastSelfCheckedAt(),
                channel.errorSummary(),
                channel.knowledgeBaseIds(),
                channel.createdAt(),
                channel.updatedAt());
    }

    /**
     * 查询必须存在的渠道。
     *
     * @param channelId 渠道主键
     * @return 渠道记录
     */
    private ChannelRecord requireChannel(long channelId) {
        return repository.findById(channelId)
                .orElseThrow(this::channelNotFound);
    }

    /**
     * 加密新密钥或保留已有密文。
     *
     * @param secret 新密钥
     * @param existingEncryptedSecret 已有密文
     * @return 最终密文
     */
    private String encryptedSecret(
            String secret,
            String existingEncryptedSecret) {
        if (secret == null || secret.isBlank()) {
            return existingEncryptedSecret;
        }
        return credentialCipher.encrypt(secret.trim());
    }

    /**
     * 使用运行时同一适配器校验官方渠道配置和密钥。
     *
     * @param channelType 渠道类型
     * @param schemaVersion 配置结构版本
     * @param config 非敏感配置
     * @param encryptedSecret 渠道密钥密文
     */
    private void validateOfficialProtocol(
            String channelType,
            int schemaVersion,
            JsonNode config,
            String encryptedSecret) {
        try {
            protocolRegistry.require(channelType)
                    .validateConfiguration(new ChannelProtocolContext(
                            schemaVersion,
                            config,
                            credentialCipher.decrypt(encryptedSecret)));
        } catch (ChannelProtocolException | IllegalStateException exception) {
            throw validation("官方渠道协议配置无效: " + exception.getMessage());
        }
    }

    /**
     * 规范化字符串数组。
     *
     * @param values 原始值
     * @param maxLength 单项最大长度
     * @param fieldName 字段名
     * @return 去重数组
     */
    private List<String> normalizedTextList(
            List<String> values,
            int maxLength,
            String fieldName) {
        if (values == null) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String value : values) {
            normalized.add(required(value, maxLength, fieldName));
        }
        return List.copyOf(normalized);
    }

    /**
     * 规范化可选枚举。
     *
     * @param value 原始值
     * @param allowed 允许值
     * @param fieldName 字段名
     * @param optional 是否可空
     * @return 规范化值
     */
    private String normalizedEnum(
            String value,
            Set<String> allowed,
            String fieldName,
            boolean optional) {
        if (value == null || value.isBlank()) {
            if (optional) {
                return null;
            }
            throw validation(fieldName + "不能为空");
        }
        String normalized = value.trim().toUpperCase(java.util.Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw validation(fieldName + "不受支持");
        }
        return normalized;
    }

    /**
     * 读取必填文本。
     *
     * @param value 原始文本
     * @param maxLength 最大长度
     * @param fieldName 字段名
     * @return 规范化文本
     */
    private String required(
            String value,
            int maxLength,
            String fieldName) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty() || normalized.length() > maxLength) {
            throw validation(fieldName + "不能为空且不能超过 " + maxLength + " 个字符");
        }
        return normalized;
    }

    /**
     * 读取可选文本。
     *
     * @param value 原始文本
     * @param maxLength 最大长度
     * @param fieldName 字段名
     * @return 规范化文本或空值
     */
    private String normalizedOptional(
            String value,
            int maxLength,
            String fieldName) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        if (normalized.length() > maxLength) {
            throw validation(fieldName + "不能超过 " + maxLength + " 个字符");
        }
        return normalized;
    }

    /**
     * 序列化 JSON 值。
     *
     * @param value JSON 值
     * @return JSON 文本
     */
    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw validation("渠道配置无法序列化");
        }
    }

    /**
     * 读取字符串数组。
     *
     * @param json JSON 文本
     * @return 字符串数组
     */
    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (!node.isArray()) {
                return List.of();
            }
            return java.util.stream.StreamSupport.stream(
                            node.spliterator(), false)
                    .filter(JsonNode::isTextual)
                    .map(JsonNode::asText)
                    .toList();
        } catch (JacksonException exception) {
            throw validation("数据库中的渠道白名单格式无效");
        }
    }

    /**
     * 读取 JSON 对象。
     *
     * @param json JSON 文本
     * @return JSON 对象
     */
    private JsonNode readObject(String json) {
        try {
            JsonNode node = objectMapper.readTree(
                    json == null ? "{}" : json);
            return node.isObject() ? node : objectMapper.createObjectNode();
        } catch (JacksonException exception) {
            throw validation("数据库中的渠道配置格式无效");
        }
    }

    /**
     * 创建参数校验异常。
     *
     * @param detail 失败说明
     * @return 业务异常
     */
    private HaozGptProblemException validation(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "validation-failed",
                "渠道配置校验失败",
                detail);
    }

    /**
     * 创建渠道不存在异常。
     *
     * @return 业务异常
     */
    private HaozGptProblemException channelNotFound() {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "channel-not-found",
                "渠道不存在",
                "请求的渠道不存在");
    }

    public record ChannelQuery(
            int page,
            int size,
            String keyword,
            Long agentId,
            String channelType,
            String status) {
    }

    public record ChannelCommand(
            String name,
            String channelType,
            long agentId,
            String publicationMode,
            Long publicationId,
            boolean enabled,
            String accessPolicy,
            String welcomeMessage,
            String fallbackMessage,
            Integer rateLimitPerMinute,
            Integer dailyQuota,
            List<String> ipAllowlist,
            List<String> domainAllowlist,
            int configSchemaVersion,
            JsonNode config,
            String secret,
            Set<Long> knowledgeBaseIds) {
    }

    public record ChannelPage(
            int page,
            int size,
            long total,
            long totalPages,
            List<ChannelView> items) {
    }

    public record ChannelView(
            long id,
            String channelKey,
            String name,
            String channelType,
            long agentId,
            String publicationMode,
            Long publicationId,
            Long publicationVersion,
            String status,
            String accessPolicy,
            String welcomeMessage,
            String fallbackMessage,
            Integer rateLimitPerMinute,
            Integer dailyQuota,
            List<String> ipAllowlist,
            List<String> domainAllowlist,
            int configSchemaVersion,
            JsonNode config,
            boolean secretConfigured,
            String selfCheckStatus,
            OffsetDateTime lastSelfCheckedAt,
            String errorSummary,
            Set<Long> knowledgeBaseIds,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record SelfCheckView(
            long channelId,
            String status,
            OffsetDateTime checkedAt,
            String errorSummary) {
    }

    private record ValidatedChannel(
            String name,
            String channelType,
            long agentId,
            String publicationMode,
            Long publicationId,
            String status,
            String accessPolicy,
            String welcomeMessage,
            String fallbackMessage,
            Integer rateLimitPerMinute,
            Integer dailyQuota,
            List<String> ipAllowlist,
            List<String> domainAllowlist,
            int configSchemaVersion,
            JsonNode config,
            String encryptedSecret,
            Set<Long> knowledgeBaseIds,
            PublishedExecution publication) {
    }
}
