package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.ArchiveResourceContributor;
import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchivePreview;
import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchiveSelection;
import com.haozgpt.module.system.repository.ArchiveRepository;
import com.haozgpt.module.system.repository.ArchiveRepository.ArchiveBatchRecord;
import com.haozgpt.module.system.repository.ArchiveRepository.ArchiveItemRecord;
import com.haozgpt.module.system.repository.ArchiveRepository.ArchivePolicyRecord;
import com.haozgpt.module.system.repository.OperationTaskRepository;
import com.haozgpt.module.system.service.StorageGovernanceService.PageView;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 提供归档策略、预览、执行和恢复管理能力。
 */
@Service
public class ArchiveService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int DEFAULT_SELECTION_LIMIT = 1000;
    private static final TypeReference<Map<String, Object>> MAP_TYPE =
            new TypeReference<>() {
            };

    private final ArchiveRepository repository;
    private final OperationTaskRepository taskRepository;
    private final Map<String, ArchiveResourceContributor> contributors;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * 创建使用系统时钟的归档服务。
     *
     * @param repository 归档仓储
     * @param taskRepository 运维任务仓储
     * @param contributors 编译期归档贡献器
     * @param objectMapper JSON 编解码器
     */
    @Autowired
    public ArchiveService(
            ArchiveRepository repository,
            OperationTaskRepository taskRepository,
            List<ArchiveResourceContributor> contributors,
            ObjectMapper objectMapper) {
        this(
                repository,
                taskRepository,
                contributors,
                objectMapper,
                Clock.systemUTC());
    }

    /**
     * 创建可注入时钟的归档服务。
     *
     * @param repository 归档仓储
     * @param taskRepository 运维任务仓储
     * @param contributors 编译期归档贡献器
     * @param objectMapper JSON 编解码器
     * @param clock 时钟
     */
    ArchiveService(
            ArchiveRepository repository,
            OperationTaskRepository taskRepository,
            List<ArchiveResourceContributor> contributors,
            ObjectMapper objectMapper,
            Clock clock) {
        this.repository = repository;
        this.taskRepository = taskRepository;
        this.contributors = buildContributorRegistry(contributors);
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 返回按字典序排列的编译期归档资源类型。
     *
     * @return 资源类型
     */
    public List<String> resourceTypes() {
        return contributors.keySet().stream().sorted().toList();
    }

    /**
     * 分页查询归档策略。
     *
     * @param page 页码
     * @param size 每页数量
     * @return 策略分页
     */
    public PageView<PolicyView> listPolicies(int page, int size) {
        int offset = paginationOffset(page, size);
        var result = repository.findPolicies(offset, size);
        return new PageView<>(
                page,
                size,
                result.total(),
                totalPages(result.total(), size),
                result.items().stream().map(this::toPolicyView).toList());
    }

    /**
     * 更新归档策略启停状态。
     *
     * @param policyId 策略主键
     * @param enabled 是否启用
     * @return 更新后的策略
     */
    @Transactional
    public PolicyView setPolicyEnabled(
            long policyId,
            boolean enabled) {
        if (policyId <= 0) {
            throw invalidPolicy("归档策略主键无效");
        }
        ArchivePolicyRecord policy = requirePolicy(policyId);
        if (policy.enabled() == enabled) {
            return toPolicyView(policy);
        }
        if (!repository.updatePolicyEnabled(
                policyId,
                enabled,
                clock.instant())) {
            throw policyConflict("归档策略状态已变化");
        }
        return toPolicyView(requirePolicy(policyId));
    }

    /**
     * 创建一条已校验的归档策略。
     *
     * @param administratorId 创建管理员
     * @param command 策略命令
     * @return 已创建策略
     */
    public PolicyView createPolicy(
            long administratorId,
            PolicyCommand command) {
        if (administratorId <= 0 || command == null) {
            throw invalidPolicy("归档策略参数无效");
        }
        String name = normalizeText(command.name());
        String resourceType = normalizeUpper(command.resourceType());
        String executionMode = normalizeUpper(command.executionMode());
        String scheduleCron = normalizeOptional(command.scheduleCron());
        String storageType = normalizeUpper(command.storageType());
        String archiveBucket = normalizeText(command.archiveBucket());
        String archivePrefix = normalizeArchivePrefix(
                command.archivePrefix());
        if (name.length() > 100
                || command.retentionDays() <= 0
                || archiveBucket.length() > 128
                || archiveBucket.indexOf('/') >= 0
                || archiveBucket.indexOf('\\') >= 0) {
            throw invalidPolicy("归档策略名称、保留期或 Bucket 无效");
        }
        requireContributor(resourceType);
        validateExecution(executionMode, scheduleCron);
        if (!"MINIO".equals(storageType)) {
            throw invalidPolicy("首期归档存储类型只支持 MINIO");
        }
        Map<String, Object> selectionConfig =
                command.selectionConfig() == null
                        ? Map.of()
                        : new LinkedHashMap<>(command.selectionConfig());
        validateSelectionLimit(selectionConfig.get("limit"));
        String selectionConfigJson = writeJson(selectionConfig);
        Instant now = clock.instant();
        try {
            return toPolicyView(repository.createPolicy(
                    name,
                    resourceType,
                    command.retentionDays(),
                    executionMode,
                    scheduleCron,
                    selectionConfigJson,
                    storageType,
                    archiveBucket,
                    archivePrefix,
                    command.enabled(),
                    administratorId,
                    now));
        } catch (RuntimeException exception) {
            throw policyConflict("归档策略名称已存在或状态已变化");
        }
    }

    /**
     * 领取一条到期策略，生成预览并自动创建归档导出任务。
     *
     * @return 是否调度了一条策略
     */
    @Transactional
    public boolean scheduleNextDuePolicy() {
        Instant scheduledAt = clock.instant();
        for (ArchivePolicyRecord policy
                : repository.findEnabledScheduledPolicies(MAX_PAGE_SIZE)) {
            OffsetDateTime nextRun = CronExpression
                    .parse(policy.scheduleCron())
                    .next(policy.updatedAt());
            if (nextRun == null
                    || nextRun.toInstant().isAfter(scheduledAt)
                    || !repository.claimScheduledPolicy(
                            policy.id(),
                            policy.updatedAt(),
                            scheduledAt)) {
                continue;
            }
            ArchivePreview preview = createPreview(policy, scheduledAt);
            ArchiveBatchRecord batch = repository.createBatch(
                    policy.id(),
                    preview,
                    policy.createdByUserId(),
                    scheduledAt);
            long operationTaskId = taskRepository.create(
                    "ARCHIVE_EXPORT",
                    "ARCHIVE_BATCH",
                    Long.toString(batch.id()),
                    writeJson(Map.of("batchId", batch.id())),
                    scheduledAt,
                    policy.createdByUserId());
            if (!repository.approveBatch(
                    batch.id(),
                    operationTaskId,
                    policy.createdByUserId(),
                    scheduledAt)) {
                throw batchConflict("定时归档批次状态已变化");
            }
            return true;
        }
        return false;
    }

    /**
     * 使用策略创建一次稳定截止时间的归档预览。
     *
     * @param policyId 策略主键
     * @param administratorId 预览管理员
     * @return 已创建预览批次
     */
    public BatchView preview(
            long policyId,
            long administratorId) {
        if (policyId <= 0 || administratorId <= 0) {
            throw invalidPolicy("归档预览参数无效");
        }
        ArchivePolicyRecord policy = requirePolicy(policyId);
        Instant createdAt = clock.instant();
        ArchivePreview preview = createPreview(policy, createdAt);
        return toBatchView(repository.createBatch(
                policyId,
                preview,
                administratorId,
                createdAt));
    }

    /**
     * 使用策略计算稳定截止时间并生成归档预览。
     *
     * @param policy 归档策略
     * @param createdAt 预览创建时间
     * @return 归档预览
     */
    private ArchivePreview createPreview(
            ArchivePolicyRecord policy,
            Instant createdAt) {
        Instant cutoff;
        try {
            cutoff = createdAt.minus(
                    Duration.ofDays(policy.retentionDays()));
        } catch (ArithmeticException exception) {
            throw invalidPolicy("归档保留天数超出允许范围");
        }
        int limit = selectionLimit(policy.selectionConfigJson());
        return requireContributor(policy.resourceType())
                .preview(new ArchiveSelection(
                        policy.resourceType(),
                        cutoff,
                        limit));
    }

    /**
     * 分页查询归档批次。
     *
     * @param policyId 可选策略主键
     * @param page 页码
     * @param size 每页数量
     * @return 批次分页
     */
    public PageView<BatchView> listBatches(
            Long policyId,
            int page,
            int size) {
        if (policyId != null && policyId <= 0) {
            throw invalidQuery("归档策略主键无效");
        }
        int offset = paginationOffset(page, size);
        var result = repository.findBatches(policyId, offset, size);
        return new PageView<>(
                page,
                size,
                result.total(),
                totalPages(result.total(), size),
                result.items().stream().map(this::toBatchView).toList());
    }

    /**
     * 分页查询归档批次条目。
     *
     * @param batchId 批次主键
     * @param page 页码
     * @param size 每页数量
     * @return 归档项分页
     */
    public PageView<ItemView> listItems(
            long batchId,
            int page,
            int size) {
        if (batchId <= 0) {
            throw invalidQuery("归档批次主键无效");
        }
        int offset = paginationOffset(page, size);
        var result = repository.findItems(batchId, offset, size);
        return new PageView<>(
                page,
                size,
                result.total(),
                totalPages(result.total(), size),
                result.items().stream().map(this::toItemView).toList());
    }

    /**
     * 批准预览批次并创建归档导出任务。
     *
     * @param batchId 批次主键
     * @param administratorId 批准管理员
     * @return 已关联任务的批次
     */
    @Transactional
    public BatchView execute(
            long batchId,
            long administratorId) {
        ArchiveBatchRecord batch = requireBatch(batchId);
        if (!"PREVIEWED".equals(batch.status())) {
            throw batchConflict("只有 PREVIEWED 批次允许执行");
        }
        Instant now = clock.instant();
        long operationTaskId = taskRepository.create(
                "ARCHIVE_EXPORT",
                "ARCHIVE_BATCH",
                Long.toString(batchId),
                writeJson(Map.of("batchId", batchId)),
                now,
                administratorId);
        if (!repository.approveBatch(
                batchId,
                operationTaskId,
                administratorId,
                now)) {
            throw batchConflict("归档批次状态已变化");
        }
        return toBatchView(requireBatch(batchId));
    }

    /**
     * 为已验证成功批次创建整批或选择恢复任务。
     *
     * @param batchId 批次主键
     * @param administratorId 恢复管理员
     * @param resourceIds 可选资源主键
     * @return 已关联恢复任务的批次
     */
    @Transactional
    public BatchView restore(
            long batchId,
            long administratorId,
            List<String> resourceIds) {
        ArchiveBatchRecord batch = requireBatch(batchId);
        if (!Set.of("SUCCEEDED", "FAILED").contains(batch.status())
                || batch.verifiedAt() == null
                || batch.manifestBucket() == null
                || batch.manifestObjectKey() == null
                || batch.manifestHash() == null) {
            throw batchConflict("只有清单已验证的完成批次允许恢复");
        }
        List<String> normalizedIds = normalizeResourceIds(resourceIds);
        if (!normalizedIds.isEmpty()) {
            Set<String> batchIds = repository.findAllItems(batchId).stream()
                    .map(ArchiveItemRecord::resourceId)
                    .collect(java.util.stream.Collectors.toSet());
            if (!batchIds.containsAll(normalizedIds)) {
                throw invalidRestore("恢复资源必须全部属于当前批次");
            }
        }
        Instant now = clock.instant();
        long operationTaskId = taskRepository.create(
                "ARCHIVE_RESTORE",
                "ARCHIVE_BATCH",
                Long.toString(batchId),
                writeJson(Map.of("resourceIds", normalizedIds)),
                now,
                administratorId);
        if (!repository.linkRestoreTask(
                batchId,
                operationTaskId,
                now)) {
            throw batchConflict("归档批次状态已变化");
        }
        return toBatchView(requireBatch(batchId));
    }

    /**
     * 查找指定资源类型的归档贡献器。
     *
     * @param resourceType 资源类型
     * @return 归档贡献器
     */
    ArchiveResourceContributor requireContributor(String resourceType) {
        ArchiveResourceContributor contributor =
                contributors.get(resourceType);
        if (contributor == null) {
            throw invalidPolicy("未知归档资源类型");
        }
        return contributor;
    }

    /**
     * 从选择配置读取首期支持的批次上限。
     *
     * @param selectionConfigJson 选择配置 JSON
     * @return 批次上限
     */
    int selectionLimit(String selectionConfigJson) {
        Map<String, Object> config = readMap(selectionConfigJson);
        Object value = config.get("limit");
        validateSelectionLimit(value);
        return value == null
                ? DEFAULT_SELECTION_LIMIT
                : ((Number) value).intValue();
    }

    /**
     * 构建拒绝重复类型的编译期贡献器注册表。
     *
     * @param contributors 归档贡献器
     * @return 不可变注册表
     */
    private Map<String, ArchiveResourceContributor> buildContributorRegistry(
            List<ArchiveResourceContributor> contributors) {
        Map<String, ArchiveResourceContributor> registry =
                new LinkedHashMap<>();
        for (ArchiveResourceContributor contributor : contributors) {
            if (contributor == null
                    || contributor.supportedResourceTypes() == null) {
                throw new IllegalStateException("归档贡献器注册信息无效");
            }
            for (String rawType : contributor.supportedResourceTypes()) {
                String resourceType = normalizeUpper(rawType);
                ArchiveResourceContributor previous =
                        registry.putIfAbsent(resourceType, contributor);
                if (previous != null) {
                    throw new IllegalStateException(
                            "归档资源类型重复注册: " + resourceType);
                }
            }
        }
        return Collections.unmodifiableMap(registry);
    }

    /**
     * 校验手工或定时执行方式。
     *
     * @param executionMode 执行方式
     * @param scheduleCron 可选 Cron
     */
    private void validateExecution(
            String executionMode,
            String scheduleCron) {
        if ("MANUAL".equals(executionMode)) {
            if (scheduleCron != null) {
                throw invalidPolicy("MANUAL 策略不能配置 Cron");
            }
            return;
        }
        if (!"SCHEDULED".equals(executionMode)
                || scheduleCron == null
                || !CronExpression.isValidExpression(scheduleCron)) {
            throw invalidPolicy("SCHEDULED 策略必须配置有效 Cron");
        }
    }

    /**
     * 校验首期选择配置中的 limit。
     *
     * @param value 可选 limit
     */
    private void validateSelectionLimit(Object value) {
        if (value == null) {
            return;
        }
        if (!(value instanceof Number number)
                || number.doubleValue() != number.intValue()
                || number.intValue() < 1
                || number.intValue() > DEFAULT_SELECTION_LIMIT) {
            throw invalidPolicy("selectionConfig.limit 必须在 1 到 1000 之间");
        }
    }

    /**
     * 规范化并校验归档对象前缀。
     *
     * @param value 原始前缀
     * @return 安全前缀
     */
    private String normalizeArchivePrefix(String value) {
        String prefix = normalizeText(value);
        if (prefix.length() > 512
                || prefix.startsWith("/")
                || prefix.endsWith("/")
                || prefix.indexOf('\\') >= 0
                || prefix.chars().anyMatch(Character::isISOControl)) {
            throw invalidPolicy("归档对象前缀无效");
        }
        for (String segment : prefix.split("/", -1)) {
            if (segment.isBlank()
                    || ".".equals(segment)
                    || "..".equals(segment)) {
                throw invalidPolicy("归档对象前缀禁止空段或路径穿越");
            }
        }
        return prefix;
    }

    /**
     * 规范化选择恢复资源主键。
     *
     * @param resourceIds 原始资源主键
     * @return 去重后的资源主键
     */
    private List<String> normalizeResourceIds(List<String> resourceIds) {
        if (resourceIds == null || resourceIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String resourceId : resourceIds) {
            String value = normalizeText(resourceId);
            if (value.length() > 128
                    || value.indexOf('/') >= 0
                    || value.indexOf('\\') >= 0
                    || value.chars().anyMatch(Character::isISOControl)) {
                throw invalidRestore("恢复资源主键无效");
            }
            normalized.add(value);
        }
        return List.copyOf(normalized);
    }

    /**
     * 读取必须存在的归档策略。
     *
     * @param policyId 策略主键
     * @return 归档策略
     */
    private ArchivePolicyRecord requirePolicy(long policyId) {
        return repository.findPolicy(policyId)
                .orElseThrow(() -> notFound("归档策略不存在"));
    }

    /**
     * 读取必须存在的归档批次。
     *
     * @param batchId 批次主键
     * @return 归档批次
     */
    private ArchiveBatchRecord requireBatch(long batchId) {
        if (batchId <= 0) {
            throw invalidQuery("归档批次主键无效");
        }
        return repository.findBatch(batchId)
                .orElseThrow(() -> notFound("归档批次不存在"));
    }

    /**
     * 校验分页参数并计算偏移。
     *
     * @param page 页码
     * @param size 每页数量
     * @return 起始偏移
     */
    private int paginationOffset(int page, int size) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) {
            throw invalidQuery("分页参数必须为正数且每页不能超过 100 条");
        }
        try {
            return Math.multiplyExact(page - 1, size);
        } catch (ArithmeticException exception) {
            throw invalidQuery("分页页码超出允许范围");
        }
    }

    /**
     * 计算分页总页数。
     *
     * @param total 总记录数
     * @param size 每页数量
     * @return 总页数
     */
    private long totalPages(long total, int size) {
        return total == 0 ? 0 : (total + size - 1) / size;
    }

    /**
     * 将策略记录转换为管理视图。
     *
     * @param record 策略记录
     * @return 策略视图
     */
    private PolicyView toPolicyView(ArchivePolicyRecord record) {
        return new PolicyView(
                record.id(),
                record.name(),
                record.resourceType(),
                record.retentionDays(),
                record.executionMode(),
                record.scheduleCron(),
                readMap(record.selectionConfigJson()),
                record.storageType(),
                record.archiveBucket(),
                record.archivePrefix(),
                record.enabled(),
                record.createdByUserId(),
                record.createdAt(),
                record.updatedAt());
    }

    /**
     * 将批次记录转换为管理视图。
     *
     * @param record 批次记录
     * @return 批次视图
     */
    private BatchView toBatchView(ArchiveBatchRecord record) {
        return new BatchView(
                record.id(),
                record.policyId(),
                record.status(),
                record.rangeStart(),
                record.rangeEnd(),
                record.itemCount(),
                record.estimatedBytes(),
                record.manifestBucket(),
                record.manifestObjectKey(),
                record.manifestHash(),
                record.operationTaskId(),
                record.createdByUserId(),
                record.approvedByUserId(),
                record.approvedAt(),
                record.verifiedAt(),
                record.completedAt(),
                record.errorSummary(),
                record.createdAt(),
                record.updatedAt());
    }

    /**
     * 将归档项记录转换为管理视图。
     *
     * @param record 归档项记录
     * @return 归档项视图
     */
    private ItemView toItemView(ArchiveItemRecord record) {
        return new ItemView(
                record.id(),
                record.batchId(),
                record.resourceType(),
                record.resourceId(),
                record.restoreOrder(),
                record.archiveObjectKey(),
                record.payloadHash(),
                record.payloadSize(),
                record.restoreStatus(),
                record.restoredAt(),
                record.restoreErrorSummary(),
                record.createdAt(),
                record.updatedAt());
    }

    /**
     * 规范化必填文本。
     *
     * @param value 原始文本
     * @return 去除首尾空白的文本
     */
    private String normalizeText(String value) {
        if (value == null || value.isBlank()) {
            throw invalidPolicy("归档策略必填字段不能为空");
        }
        return value.trim();
    }

    /**
     * 规范化必填枚举文本。
     *
     * @param value 原始文本
     * @return 大写枚举文本
     */
    private String normalizeUpper(String value) {
        return normalizeText(value).toUpperCase(Locale.ROOT);
    }

    /**
     * 规范化可选文本。
     *
     * @param value 原始文本
     * @return 去除首尾空白的文本或空
     */
    private String normalizeOptional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 序列化非敏感 JSON。
     *
     * @param value 待序列化值
     * @return JSON 文本
     */
    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("归档参数序列化失败", exception);
        }
    }

    /**
     * 读取 JSON 对象。
     *
     * @param json JSON 文本
     * @return JSON 对象
     */
    private Map<String, Object> readMap(String json) {
        try {
            Map<String, Object> value = objectMapper.readValue(json, MAP_TYPE);
            return Collections.unmodifiableMap(
                    new LinkedHashMap<>(value));
        } catch (JacksonException exception) {
            throw new IllegalStateException("归档选择配置读取失败", exception);
        }
    }

    /**
     * 创建策略参数错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException invalidPolicy(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "archive-policy-invalid",
                "归档策略参数无效",
                detail);
    }

    /**
     * 创建归档查询错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException invalidQuery(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "archive-query-invalid",
                "归档查询参数无效",
                detail);
    }

    /**
     * 创建恢复参数错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException invalidRestore(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "archive-restore-invalid",
                "归档恢复参数无效",
                detail);
    }

    /**
     * 创建归档资源不存在错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException notFound(String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "archive-not-found",
                "归档资源不存在",
                detail);
    }

    /**
     * 创建归档批次状态冲突错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException batchConflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "archive-batch-conflict",
                "归档批次操作冲突",
                detail);
    }

    /**
     * 创建归档策略持久化冲突错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException policyConflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "archive-policy-conflict",
                "归档策略操作冲突",
                detail);
    }

    public record PolicyCommand(
            String name,
            String resourceType,
            int retentionDays,
            String executionMode,
            String scheduleCron,
            Map<String, Object> selectionConfig,
            String storageType,
            String archiveBucket,
            String archivePrefix,
            boolean enabled) {
    }

    public record PolicyView(
            long id,
            String name,
            String resourceType,
            int retentionDays,
            String executionMode,
            String scheduleCron,
            Map<String, Object> selectionConfig,
            String storageType,
            String archiveBucket,
            String archivePrefix,
            boolean enabled,
            long createdByUserId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record BatchView(
            long id,
            long policyId,
            String status,
            OffsetDateTime rangeStart,
            OffsetDateTime rangeEnd,
            long itemCount,
            Long estimatedBytes,
            String manifestBucket,
            String manifestObjectKey,
            String manifestHash,
            Long operationTaskId,
            long createdByUserId,
            Long approvedByUserId,
            OffsetDateTime approvedAt,
            OffsetDateTime verifiedAt,
            OffsetDateTime completedAt,
            String errorSummary,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record ItemView(
            long id,
            long batchId,
            String resourceType,
            String resourceId,
            int restoreOrder,
            String archiveObjectKey,
            String payloadHash,
            long payloadSize,
            String restoreStatus,
            OffsetDateTime restoredAt,
            String restoreErrorSummary,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }
}
