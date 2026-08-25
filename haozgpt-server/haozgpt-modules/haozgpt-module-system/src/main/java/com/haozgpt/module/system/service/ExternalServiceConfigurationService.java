package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.ExternalServiceConfigurationApi;
import com.haozgpt.module.system.api.ExternalServiceConfigurationSnapshot;
import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import com.haozgpt.module.system.repository.ExternalServiceConfigurationRepository;
import com.haozgpt.module.system.repository.ExternalServiceConfigurationRepository.ExternalServiceRecord;
import com.haozgpt.module.system.repository.ExternalServiceConfigurationRepository.UsageImpact;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import com.haozgpt.security.core.PublicHttpTargetPolicy.TargetRejectedException;
import com.haozgpt.web.error.HaozGptProblemException;
import java.net.URI;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 管理 MinerU、ASR 和 TTS 外部服务配置。
 */
@Service
public class ExternalServiceConfigurationService
        implements ExternalServiceConfigurationApi {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private static final Set<String> SERVICE_TYPES = Set.of("MINERU", "ASR", "TTS");
    private static final Set<String> PROVIDERS = Set.of("GENERIC_HTTP");
    private static final Set<String> COMMON_CONFIG_KEYS = Set.of(
            "testPath",
            "requestTimeoutMs",
            "maxResponseBytes");
    private static final Map<String, Set<String>> TYPE_CONFIG_KEYS = Map.of(
            "MINERU", Set.of(
                    "parsePath",
                    "maxFileBytes",
                    "allowedContentTypes"),
            "ASR", Set.of(
                    "recognizePath",
                    "maxFileBytes",
                    "allowedContentTypes"),
            "TTS", Set.of(
                    "synthesizePath",
                    "maxTextCharacters",
                    "allowedResponseContentTypes"));

    private final ExternalServiceConfigurationRepository repository;
    private final AesGcmCredentialCipher credentialCipher;
    private final PublicHttpTargetPolicy targetPolicy;
    private final GenericHttpExternalServiceTester serviceTester;
    private final ObjectMapper objectMapper;

    /**
     * 创建外部服务配置服务。
     *
     * @param repository 外部服务配置仓储
     * @param credentialCipher 凭证加密器
     * @param targetPolicy 公网目标策略
     * @param serviceTester 通用 HTTP 自检器
     * @param objectMapper JSON 编解码器
     */
    public ExternalServiceConfigurationService(
            ExternalServiceConfigurationRepository repository,
            AesGcmCredentialCipher credentialCipher,
            PublicHttpTargetPolicy targetPolicy,
            GenericHttpExternalServiceTester serviceTester,
            ObjectMapper objectMapper) {
        this.repository = repository;
        this.credentialCipher = credentialCipher;
        this.targetPolicy = targetPolicy;
        this.serviceTester = serviceTester;
        this.objectMapper = objectMapper;
    }

    /**
     * 查询全部或指定类型的脱敏配置。
     *
     * @param serviceType 可选服务类型
     * @return 脱敏配置
     */
    public List<ExternalServiceView> list(String serviceType) {
        String normalizedType = serviceType == null || serviceType.isBlank()
                ? null
                : normalizeServiceType(serviceType);
        return repository.findAll(normalizedType).stream().map(this::toView).toList();
    }

    /**
     * 创建外部服务配置并加密保存凭证。
     *
     * @param createdByUserId 创建管理员主键
     * @param command 配置命令
     * @return 已创建配置
     */
    @Transactional
    public ExternalServiceView create(
            long createdByUserId,
            ExternalServiceCommand command) {
        ValidatedCommand validated = validate(command, true);
        if ("ENABLED".equals(validated.status())) {
            throw testRequired("新配置必须先完成自检才能启用");
        }
        ExternalServiceRecord draft = new ExternalServiceRecord(
                null,
                validated.name(),
                validated.serviceType(),
                validated.providerCode(),
                validated.baseUrl(),
                credentialCipher.encrypt(validated.credential()),
                validated.configSchemaVersion(),
                writeConfig(validated.config()),
                "DISABLED",
                "UNTESTED",
                null,
                null,
                createdByUserId,
                null,
                null);
        try {
            return toView(repository.create(draft));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("同类型下的配置名称已经存在");
        }
    }

    /**
     * 更新外部服务配置，凭证留空时保留原值。
     *
     * @param configurationId 配置主键
     * @param command 配置命令
     * @return 已更新配置
     */
    @Transactional
    public ExternalServiceView update(
            long configurationId,
            ExternalServiceCommand command) {
        ExternalServiceRecord existing = requireRecord(configurationId);
        ValidatedCommand validated = validate(command, false);
        if (!existing.serviceType().equals(validated.serviceType())) {
            throw invalid("外部服务类型创建后不能修改");
        }
        boolean credentialChanged = validated.credential() != null
                && !validated.credential().isBlank();
        String encryptedCredential = credentialChanged
                ? credentialCipher.encrypt(validated.credential())
                : existing.encryptedCredential();
        String configJson = writeConfig(validated.config());
        boolean resetTestStatus = credentialChanged
                || !existing.providerCode().equals(validated.providerCode())
                || !existing.baseUrl().equals(validated.baseUrl())
                || existing.configSchemaVersion() != validated.configSchemaVersion()
                || !existing.configJson().equals(configJson);
        ExternalServiceRecord update = new ExternalServiceRecord(
                configurationId,
                validated.name(),
                existing.serviceType(),
                validated.providerCode(),
                validated.baseUrl(),
                encryptedCredential,
                validated.configSchemaVersion(),
                configJson,
                resetTestStatus ? "DISABLED" : existing.status(),
                resetTestStatus ? "UNTESTED" : existing.testStatus(),
                resetTestStatus ? null : existing.lastTestedAt(),
                resetTestStatus ? null : existing.errorSummary(),
                existing.createdByUserId(),
                existing.createdAt(),
                existing.updatedAt());
        try {
            return toView(repository.update(update, resetTestStatus));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("同类型下的配置名称已经存在");
        }
    }

    /**
     * 启用或停用配置，启用前必须通过最近一次自检。
     *
     * @param configurationId 配置主键
     * @param status 目标状态
     * @return 状态变更和引用影响
     */
    @Transactional
    public StatusUpdateView updateStatus(
            long configurationId,
            String status) {
        ExternalServiceRecord existing = requireRecord(configurationId);
        String normalizedStatus = normalizeStatus(status);
        if ("ENABLED".equals(normalizedStatus)) {
            repository.lockServiceType(existing.serviceType());
            existing = requireRecord(configurationId);
            if (!"SUCCEEDED".equals(existing.testStatus())) {
                throw testRequired("外部服务配置必须先通过自检");
            }
            boolean anotherEnabled = repository.findEnabled(
                            existing.serviceType())
                    .stream()
                    .anyMatch(record -> !record.id().equals(configurationId));
            if (anotherEnabled) {
                throw conflict("同一服务类型只能启用一条配置");
            }
        }
        ExternalServiceRecord updated = repository.updateStatus(
                configurationId,
                normalizedStatus);
        UsageImpact impact = "DISABLED".equals(normalizedStatus)
                ? repository.findUsageImpact(configurationId)
                : new UsageImpact(0, 0, 0);
        return new StatusUpdateView(toView(updated), impact);
    }

    /**
     * 执行一次不保存供应商原始正文的连接自检。
     *
     * @param configurationId 配置主键
     * @return 脱敏自检结果
     */
    public ExternalServiceTestView test(long configurationId) {
        ExternalServiceRecord record = requireRecord(configurationId);
        ExternalServiceRuntimeConfiguration runtime = toRuntime(record, false);
        Instant testedAt = Instant.now();
        GenericHttpExternalServiceTester.TestResult result;
        try {
            result = serviceTester.test(runtime);
        } catch (RuntimeException exception) {
            String summary = safeTestSummary(exception);
            persistTestResult(
                    record,
                    "FAILED",
                    testedAt,
                    summary);
            return new ExternalServiceTestView(
                    false,
                    List.of(),
                    null,
                    summary,
                    testedAt);
        }
        persistTestResult(
                record,
                "SUCCEEDED",
                testedAt,
                null);
        return new ExternalServiceTestView(
                true,
                result.capabilities(),
                result.providerVersion(),
                null,
                testedAt);
    }

    /**
     * 仅在配置未变化时保存自检结果。
     *
     * @param record 自检读取的配置快照
     * @param testStatus 自检状态
     * @param testedAt 自检时间
     * @param errorSummary 脱敏错误摘要
     */
    private void persistTestResult(
            ExternalServiceRecord record,
            String testStatus,
            Instant testedAt,
            String errorSummary) {
        if (repository.updateTestResult(
                record.id(),
                record.updatedAt(),
                testStatus,
                testedAt,
                errorSummary).isEmpty()) {
            throw conflict("自检期间配置已变化，请重新测试");
        }
    }

    /**
     * 查询配置停用影响。
     *
     * @param configurationId 配置主键
     * @return 引用影响
     */
    public UsageImpact usageImpact(long configurationId) {
        requireRecord(configurationId);
        return repository.findUsageImpact(configurationId);
    }

    /**
     * 查询指定类型下已启用的脱敏配置。
     *
     * @param serviceType 外部服务类型
     * @return 已启用快照
     */
    @Override
    public List<ExternalServiceConfigurationSnapshot> listEnabled(String serviceType) {
        String normalizedType = normalizeServiceType(serviceType);
        return repository.findEnabled(normalizedType).stream()
                .map(this::toSnapshot)
                .toList();
    }

    /**
     * 读取已启用的脱敏配置快照。
     *
     * @param configurationId 配置主键
     * @param expectedServiceType 期望服务类型
     * @return 脱敏配置快照
     */
    @Override
    public ExternalServiceConfigurationSnapshot snapshot(
            long configurationId,
            String expectedServiceType) {
        return toSnapshot(requireEnabled(configurationId, expectedServiceType));
    }

    /**
     * 为后端适配器解析已启用配置和凭证。
     *
     * @param configurationId 配置主键
     * @param expectedServiceType 期望服务类型
     * @return 外部服务运行配置
     */
    @Override
    public ExternalServiceRuntimeConfiguration resolveRuntime(
            long configurationId,
            String expectedServiceType) {
        return toRuntime(requireEnabled(configurationId, expectedServiceType), true);
    }

    /**
     * 校验并规范化管理输入。
     *
     * @param command 配置命令
     * @param requireCredential 是否要求凭证
     * @return 规范化命令
     */
    private ValidatedCommand validate(
            ExternalServiceCommand command,
            boolean requireCredential) {
        if (command == null
                || command.name() == null
                || command.name().isBlank()
                || command.name().length() > 100) {
            throw invalid("配置名称不能为空且不能超过 100 个字符");
        }
        String serviceType = normalizeServiceType(command.serviceType());
        String providerCode = command.providerCode() == null
                ? ""
                : command.providerCode().trim().toUpperCase();
        if (!PROVIDERS.contains(providerCode)) {
            throw invalid("供应商适配器编码不受支持");
        }
        if (requireCredential
                && (command.credential() == null || command.credential().isBlank())) {
            throw invalid("服务凭证不能为空");
        }
        if (command.credential() != null && command.credential().length() > 8192) {
            throw invalid("服务凭证长度超过限制");
        }
        if (command.configSchemaVersion() != 1) {
            throw invalid("仅支持外部服务配置 Schema 1");
        }
        String baseUrl = normalizeBaseUrl(command.baseUrl());
        validateTarget(baseUrl);
        Map<String, Object> config = validateConfig(serviceType, command.config());
        return new ValidatedCommand(
                command.name().trim(),
                serviceType,
                providerCode,
                baseUrl,
                command.credential(),
                command.configSchemaVersion(),
                config,
                normalizeStatus(command.status()));
    }

    /**
     * 校验配置只包含当前通用 HTTP 适配器支持的非敏感字段。
     *
     * @param serviceType 服务类型
     * @param config 非敏感配置
     * @return 只读配置
     */
    private Map<String, Object> validateConfig(
            String serviceType,
            Map<String, Object> config) {
        Map<String, Object> normalized = config == null
                ? Map.of()
                : new LinkedHashMap<>(config);
        Set<String> allowedKeys = new java.util.HashSet<>(COMMON_CONFIG_KEYS);
        allowedKeys.addAll(TYPE_CONFIG_KEYS.get(serviceType));
        if (!allowedKeys.containsAll(normalized.keySet())) {
            throw invalid("外部服务配置包含不受支持或可能敏感的字段");
        }
        for (Map.Entry<String, Object> entry : normalized.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (key.endsWith("Path")) {
                validateRelativePath(key, value);
            } else if (key.endsWith("Bytes")
                    || key.endsWith("Ms")
                    || key.endsWith("Characters")) {
                validatePositiveInteger(key, value);
            } else if (key.startsWith("allowed")) {
                validateStringList(key, value);
            }
        }
        return Collections.unmodifiableMap(normalized);
    }

    /**
     * 校验接口路径只能是本服务下的相对路径。
     *
     * @param key 字段名
     * @param value 字段值
     */
    private void validateRelativePath(String key, Object value) {
        if (!(value instanceof String path)
                || path.isBlank()
                || path.length() > 512
                || !path.startsWith("/")
                || path.startsWith("//")
                || URI.create(path).isAbsolute()) {
            throw invalid(key + " 必须是以单斜杠开头的相对路径");
        }
    }

    /**
     * 校验限制字段为正整数。
     *
     * @param key 字段名
     * @param value 字段值
     */
    private void validatePositiveInteger(String key, Object value) {
        if (!(value instanceof Number number)
                || number.longValue() <= 0
                || number.longValue() > 100_000_000L) {
            throw invalid(key + " 必须是有效正整数");
        }
    }

    /**
     * 校验允许列表只包含短字符串。
     *
     * @param key 字段名
     * @param value 字段值
     */
    private void validateStringList(String key, Object value) {
        if (!(value instanceof List<?> values)
                || values.size() > 50
                || values.stream().anyMatch(item ->
                        !(item instanceof String text)
                                || text.isBlank()
                                || text.length() > 160)) {
            throw invalid(key + " 必须是有效字符串数组");
        }
    }

    /**
     * 规范化并校验外部服务基础地址。
     *
     * @param baseUrl 基础地址
     * @return 去除尾部斜杠的地址
     */
    private String normalizeBaseUrl(String baseUrl) {
        try {
            URI uri = URI.create(baseUrl == null ? "" : baseUrl.trim());
            if (!Set.of("http", "https").contains(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getQuery() != null
                    || uri.getFragment() != null) {
                throw new IllegalArgumentException();
            }
            String normalized = uri.toString();
            return normalized.endsWith("/")
                    ? normalized.substring(0, normalized.length() - 1)
                    : normalized;
        } catch (IllegalArgumentException exception) {
            throw invalid("Base URL 必须是无查询参数的有效 HTTP 或 HTTPS 地址");
        }
    }

    /**
     * 使用统一 SSRF 策略校验配置目标。
     *
     * @param baseUrl 基础地址
     */
    private void validateTarget(String baseUrl) {
        URI target = URI.create(baseUrl);
        try {
            targetPolicy.validate(target, Set.of(target.getHost()));
        } catch (TargetRejectedException exception) {
            throw invalid(exception.getMessage());
        }
    }

    /**
     * 查询存在的配置。
     *
     * @param configurationId 配置主键
     * @return 配置记录
     */
    private ExternalServiceRecord requireRecord(long configurationId) {
        return repository.findById(configurationId)
                .orElseThrow(() -> notFound("外部服务配置不存在"));
    }

    /**
     * 查询类型匹配且已启用的配置。
     *
     * @param configurationId 配置主键
     * @param expectedServiceType 期望服务类型
     * @return 配置记录
     */
    private ExternalServiceRecord requireEnabled(
            long configurationId,
            String expectedServiceType) {
        ExternalServiceRecord record = requireRecord(configurationId);
        String normalizedType = normalizeServiceType(expectedServiceType);
        if (!normalizedType.equals(record.serviceType())) {
            throw invalid("外部服务配置类型不匹配");
        }
        if (!"ENABLED".equals(record.status())) {
            throw unavailable("外部服务配置已经停用");
        }
        List<ExternalServiceRecord> enabled = repository.findEnabled(normalizedType);
        if (enabled.size() > 1) {
            throw conflict("同一服务类型存在多条已启用配置");
        }
        if (enabled.isEmpty()
                || !enabled.getFirst().id().equals(configurationId)) {
            throw unavailable("外部服务配置不是当前启用配置");
        }
        return enabled.getFirst();
    }

    /**
     * 将记录转换为管理视图。
     *
     * @param record 配置记录
     * @return 脱敏管理视图
     */
    private ExternalServiceView toView(ExternalServiceRecord record) {
        return new ExternalServiceView(
                record.id(),
                record.name(),
                record.serviceType(),
                record.providerCode(),
                record.baseUrl(),
                record.encryptedCredential() == null
                        || record.encryptedCredential().isBlank()
                        ? null
                        : "********",
                record.configSchemaVersion(),
                readConfig(record.configJson()),
                record.status(),
                record.testStatus(),
                record.lastTestedAt(),
                record.errorSummary(),
                record.createdAt(),
                record.updatedAt());
    }

    /**
     * 将记录转换为无凭证快照。
     *
     * @param record 配置记录
     * @return 脱敏快照
     */
    private ExternalServiceConfigurationSnapshot toSnapshot(
            ExternalServiceRecord record) {
        return new ExternalServiceConfigurationSnapshot(
                record.id(),
                record.name(),
                record.serviceType(),
                record.providerCode(),
                record.baseUrl(),
                record.configSchemaVersion(),
                readConfig(record.configJson()));
    }

    /**
     * 将记录转换为后端运行配置。
     *
     * @param record 配置记录
     * @param requireEnabled 是否要求已启用
     * @return 运行配置
     */
    private ExternalServiceRuntimeConfiguration toRuntime(
            ExternalServiceRecord record,
            boolean requireEnabled) {
        if (requireEnabled && !"ENABLED".equals(record.status())) {
            throw unavailable("外部服务配置已经停用");
        }
        return new ExternalServiceRuntimeConfiguration(
                record.id(),
                record.serviceType(),
                record.providerCode(),
                record.baseUrl(),
                record.configSchemaVersion(),
                readConfig(record.configJson()),
                record.encryptedCredential() == null
                        ? null
                        : credentialCipher.decrypt(record.encryptedCredential()));
    }

    /**
     * 将非敏感配置写为稳定 JSON。
     *
     * @param config 非敏感配置
     * @return JSON 文本
     */
    private String writeConfig(Map<String, Object> config) {
        try {
            return objectMapper.writeValueAsString(config);
        } catch (JacksonException exception) {
            throw invalid("外部服务配置不是有效 JSON");
        }
    }

    /**
     * 读取数据库中的非敏感配置。
     *
     * @param configJson JSON 文本
     * @return 只读配置
     */
    private Map<String, Object> readConfig(String configJson) {
        try {
            Map<String, Object> config = objectMapper.readValue(configJson, MAP_TYPE);
            return Collections.unmodifiableMap(new LinkedHashMap<>(config));
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的外部服务配置无效", exception);
        }
    }

    /**
     * 规范化服务类型。
     *
     * @param serviceType 服务类型
     * @return 规范化类型
     */
    private String normalizeServiceType(String serviceType) {
        String normalized = serviceType == null
                ? ""
                : serviceType.trim().toUpperCase();
        if (!SERVICE_TYPES.contains(normalized)) {
            throw invalid("外部服务类型不受支持");
        }
        return normalized;
    }

    /**
     * 规范化配置状态。
     *
     * @param status 配置状态
     * @return 规范化状态
     */
    private String normalizeStatus(String status) {
        String normalized = status == null || status.isBlank()
                ? "DISABLED"
                : status.trim().toUpperCase();
        if (!Set.of("ENABLED", "DISABLED").contains(normalized)) {
            throw invalid("外部服务状态不受支持");
        }
        return normalized;
    }

    /**
     * 生成不包含供应商正文的自检错误摘要。
     *
     * @param exception 自检异常
     * @return 脱敏摘要
     */
    private String safeTestSummary(RuntimeException exception) {
        if (exception instanceof GenericHttpExternalServiceTester.ExternalServiceTestException) {
            return bounded(exception.getMessage(), 512);
        }
        if (exception instanceof TargetRejectedException) {
            return bounded(exception.getMessage(), 512);
        }
        return "外部服务自检失败";
    }

    /**
     * 限制错误摘要长度。
     *
     * @param value 原始摘要
     * @param maximum 最大字符数
     * @return 有界摘要
     */
    private String bounded(String value, int maximum) {
        String safeValue = Objects.requireNonNullElse(value, "外部服务自检失败");
        return safeValue.length() <= maximum
                ? safeValue
                : safeValue.substring(0, maximum);
    }

    /**
     * 创建参数错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "invalid-external-service",
                "外部服务配置无效",
                detail);
    }

    /**
     * 创建配置不存在错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException notFound(String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "external-service-not-found",
                "外部服务配置不存在",
                detail);
    }

    /**
     * 创建配置冲突错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException conflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "external-service-conflict",
                "外部服务配置冲突",
                detail);
    }

    /**
     * 创建自检前置错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException testRequired(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "external-service-test-required",
                "外部服务尚未通过自检",
                detail);
    }

    /**
     * 创建外部服务不可用错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException unavailable(String detail) {
        return new HaozGptProblemException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "external-service-unavailable",
                "外部服务不可用",
                detail);
    }

    public record ExternalServiceCommand(
            String name,
            String serviceType,
            String providerCode,
            String baseUrl,
            String credential,
            int configSchemaVersion,
            Map<String, Object> config,
            String status) {
    }

    public record ExternalServiceView(
            long id,
            String name,
            String serviceType,
            String providerCode,
            String baseUrl,
            String credentialMasked,
            int configSchemaVersion,
            Map<String, Object> config,
            String status,
            String testStatus,
            Instant lastTestedAt,
            String errorSummary,
            Instant createdAt,
            Instant updatedAt) {
    }

    public record StatusUpdateView(
            ExternalServiceView configuration,
            UsageImpact impact) {
    }

    public record ExternalServiceTestView(
            boolean success,
            List<String> capabilities,
            String providerVersion,
            String errorSummary,
            Instant testedAt) {
    }

    private record ValidatedCommand(
            String name,
            String serviceType,
            String providerCode,
            String baseUrl,
            String credential,
            int configSchemaVersion,
            Map<String, Object> config,
            String status) {
    }
}
