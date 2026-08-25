package com.haozgpt.module.system.service;

import com.haozgpt.module.system.repository.OperationTaskRepository;
import com.haozgpt.module.system.repository.StorageGovernanceRepository;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageCleanupRecord;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageIssueRecord;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageScanRecord;
import com.haozgpt.storage.core.port.ObjectStorage;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 提供存储扫描、问题查询和孤儿清理审批状态机。
 */
@Service
public class StorageGovernanceService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> SCAN_TYPES =
            Set.of("SNAPSHOT", "CONSISTENCY");
    private static final Set<String> ISSUE_TYPES =
            Set.of("MISSING", "ORPHAN");
    private static final Set<String> ISSUE_STATUSES =
            Set.of("OPEN", "IGNORED", "CLEANUP_REQUESTED", "RESOLVED");
    private static final Set<String> CLEANUP_STATUSES = Set.of(
            "PENDING",
            "APPROVED",
            "REJECTED",
            "WAITING_RETENTION",
            "RUNNING",
            "SUCCEEDED",
            "FAILED");

    private final StorageGovernanceRepository repository;
    private final OperationTaskRepository taskRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String managedBucket;

    /**
     * 创建使用系统时钟的存储治理服务。
     *
     * @param repository 存储治理仓储
     * @param taskRepository 运维任务仓储
     * @param objectStorage 对象存储端口
     * @param objectMapper JSON 编解码器
     */
    @Autowired
    public StorageGovernanceService(
            StorageGovernanceRepository repository,
            OperationTaskRepository taskRepository,
            ObjectStorage objectStorage,
            ObjectMapper objectMapper) {
        this(
                repository,
                taskRepository,
                objectStorage,
                objectMapper,
                Clock.systemUTC());
    }

    /**
     * 创建可注入时钟的存储治理服务。
     *
     * @param repository 存储治理仓储
     * @param taskRepository 运维任务仓储
     * @param objectStorage 对象存储端口
     * @param objectMapper JSON 编解码器
     * @param clock 时钟
     */
    StorageGovernanceService(
            StorageGovernanceRepository repository,
            OperationTaskRepository taskRepository,
            ObjectStorage objectStorage,
            ObjectMapper objectMapper,
            Clock clock) {
        this.repository = repository;
        this.taskRepository = taskRepository;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.managedBucket = objectStorage.defaultBucket();
        if (managedBucket == null || managedBucket.isBlank()) {
            throw new IllegalStateException("受管对象存储 Bucket 未配置");
        }
    }

    /**
     * 创建快照或一致性扫描及其运维任务。
     *
     * @param administratorId 发起管理员主键
     * @param command 扫描命令
     * @return 已创建扫描
     */
    @Transactional
    public StorageScanView createScan(
            long administratorId,
            StorageScanCommand command) {
        String scanType = normalizeRequired(
                command == null ? null : command.scanType());
        if (!SCAN_TYPES.contains(scanType)) {
            throw invalidScan("扫描类型只支持 SNAPSHOT 或 CONSISTENCY");
        }
        String bucket = normalizeOptional(command.bucket());
        if (bucket == null) {
            bucket = managedBucket;
        }
        if (!managedBucket.equals(bucket) || bucket.length() > 128) {
            throw invalidScan("首期只允许扫描受管默认 Bucket");
        }
        String objectPrefix = normalizeOptional(command.objectPrefix());
        if (objectPrefix != null && objectPrefix.length() > 512) {
            throw invalidScan("对象前缀不能超过 512 个字符");
        }
        Instant now = clock.instant();
        String requestJson = writeJson(Map.of(
                "scanType", scanType,
                "bucket", bucket,
                "objectPrefix",
                objectPrefix == null ? "" : objectPrefix));
        long operationTaskId = taskRepository.create(
                "STORAGE_SCAN",
                "STORAGE_SCAN",
                "PENDING",
                requestJson,
                now,
                administratorId);
        long scanId = repository.createScan(
                operationTaskId,
                scanType,
                bucket,
                objectPrefix);
        if (!taskRepository.linkResource(
                operationTaskId,
                "STORAGE_SCAN",
                Long.toString(scanId))) {
            throw new IllegalStateException("存储扫描任务关联失败");
        }
        return new StorageScanView(
                scanId,
                operationTaskId,
                scanType,
                "MINIO",
                bucket,
                objectPrefix,
                null,
                null,
                null,
                0,
                0,
                0,
                0,
                0,
                null,
                now.atOffset(ZoneOffset.UTC));
    }

    /**
     * 分页查询存储扫描历史。
     *
     * @param page 页码
     * @param size 每页数量
     * @return 扫描分页
     */
    public PageView<StorageScanView> listScans(
            int page,
            int size) {
        int offset = paginationOffset(page, size);
        var result = repository.findScans(
                offset,
                size);
        return new PageView<>(
                page,
                size,
                result.total(),
                totalPages(result.total(), size),
                result.items().stream().map(this::toScanView).toList());
    }

    /**
     * 分页查询存储问题。
     *
     * @param issueType 可选问题类型
     * @param status 可选问题状态
     * @param page 页码
     * @param size 每页数量
     * @return 问题分页
     */
    public PageView<StorageIssueView> listIssues(
            String issueType,
            String status,
            int page,
            int size) {
        int offset = paginationOffset(page, size);
        String normalizedIssueType = normalizeOptionalUpper(issueType);
        String normalizedStatus = normalizeOptionalUpper(status);
        if (normalizedIssueType != null
                && !ISSUE_TYPES.contains(normalizedIssueType)) {
            throw invalidQuery("问题类型不支持");
        }
        if (normalizedStatus != null
                && !ISSUE_STATUSES.contains(normalizedStatus)) {
            throw invalidQuery("问题状态不支持");
        }
        var result = repository.findIssues(
                normalizedIssueType,
                normalizedStatus,
                offset,
                size);
        return new PageView<>(
                page,
                size,
                result.total(),
                totalPages(result.total(), size),
                result.items().stream().map(this::toIssueView).toList());
    }

    /**
     * 按状态分页查询清理申请。
     *
     * @param status 可选申请状态
     * @param page 页码
     * @param size 每页数量
     * @return 清理申请分页
     */
    public PageView<StorageCleanupView> listCleanups(
            String status,
            int page,
            int size) {
        int offset = paginationOffset(page, size);
        String normalizedStatus = normalizeOptionalUpper(status);
        if (normalizedStatus != null
                && !CLEANUP_STATUSES.contains(normalizedStatus)) {
            throw invalidQuery("清理申请状态不支持");
        }
        var result = repository.findCleanups(
                normalizedStatus,
                offset,
                size);
        return new PageView<>(
                page,
                size,
                result.total(),
                totalPages(result.total(), size),
                result.items().stream()
                        .map(this::toCleanupView)
                        .toList());
    }

    /**
     * 为开放孤儿问题创建清理申请，重复活动申请保持幂等。
     *
     * @param issueId 问题主键
     * @param administratorId 申请管理员主键
     * @param requestReason 申请原因
     * @return 当前清理申请
     */
    public StorageCleanupView createCleanup(
            long issueId,
            long administratorId,
            String requestReason) {
        String normalizedReason = normalizeOptional(requestReason);
        if (issueId <= 0
                || administratorId <= 0
                || normalizedReason == null
                || normalizedReason.length() > 1000) {
            throw invalidCleanup("清理申请参数无效");
        }
        var result = repository.createCleanupRequest(
                issueId,
                normalizedReason,
                administratorId);
        if (result.isPresent()) {
            return toCleanupView(result.orElseThrow());
        }
        StorageIssueRecord issue = repository.findIssue(issueId)
                .orElseThrow(this::cleanupNotFound);
        if (!"ORPHAN".equals(issue.issueType())
                || !"OPEN".equals(issue.status())) {
            throw cleanupConflict(
                    "只有 OPEN 状态的 ORPHAN 问题允许申请清理");
        }
        throw cleanupConflict("清理申请状态已变化，请刷新后重试");
    }

    /**
     * 批准或拒绝清理申请。
     *
     * @param cleanupId 清理申请主键
     * @param administratorId 审批管理员主键
     * @param command 审批命令
     * @return 当前清理申请
     */
    @Transactional
    public StorageCleanupView decideCleanup(
            long cleanupId,
            long administratorId,
            CleanupApprovalCommand command) {
        if (cleanupId <= 0 || administratorId <= 0 || command == null) {
            throw invalidCleanup("清理审批参数无效");
        }
        String decisionNote = normalizeOptional(command.decisionNote());
        if (decisionNote != null && decisionNote.length() > 1000) {
            throw invalidCleanup("审批备注不能超过 1000 个字符");
        }
        Integer retentionDays = command.retentionDays();
        if (command.approved()
                && (retentionDays == null || retentionDays <= 0)) {
            throw invalidCleanup("批准清理时保留天数必须为正数");
        }
        StorageCleanupRecord current = requireCleanup(cleanupId);
        if (command.approved()
                && "WAITING_RETENTION".equals(current.status())) {
            return toCleanupView(current);
        }
        if (!command.approved() && "REJECTED".equals(current.status())) {
            return toCleanupView(current);
        }
        if (!"PENDING".equals(current.status())) {
            throw cleanupConflict("当前清理申请状态不允许审批");
        }
        Instant now = clock.instant();
        if (!command.approved()) {
            if (!repository.rejectCleanup(
                    cleanupId,
                    administratorId,
                    decisionNote,
                    now)) {
                throw cleanupConflict("清理申请审批状态已变化");
            }
            return toCleanupView(requireCleanup(cleanupId));
        }
        Instant retentionUntil;
        try {
            retentionUntil = now.plus(Duration.ofDays(retentionDays));
        } catch (ArithmeticException exception) {
            throw invalidCleanup("保留天数超出允许范围");
        }
        long operationTaskId = taskRepository.create(
                "STORAGE_CLEANUP",
                "STORAGE_CLEANUP_REQUEST",
                Long.toString(cleanupId),
                writeJson(Map.of("cleanupRequestId", cleanupId)),
                retentionUntil,
                administratorId);
        if (!repository.approveCleanup(
                cleanupId,
                administratorId,
                decisionNote,
                retentionUntil,
                operationTaskId,
                now)) {
            throw cleanupConflict("清理申请审批状态已变化");
        }
        return toCleanupView(requireCleanup(cleanupId));
    }

    /**
     * 读取必须存在的清理申请。
     *
     * @param cleanupId 清理申请主键
     * @return 清理申请
     */
    private StorageCleanupRecord requireCleanup(long cleanupId) {
        return repository.findCleanup(cleanupId)
                .orElseThrow(this::cleanupNotFound);
    }

    /**
     * 将扫描记录转换为管理视图。
     *
     * @param record 扫描记录
     * @return 扫描视图
     */
    private StorageScanView toScanView(StorageScanRecord record) {
        return new StorageScanView(
                record.id(),
                record.operationTaskId(),
                record.scanType(),
                record.storageType(),
                record.bucket(),
                record.objectPrefix(),
                record.manifestBucket(),
                record.manifestObjectKey(),
                record.manifestHash(),
                record.objectCount(),
                record.totalSize(),
                record.referenceCount(),
                record.missingCount(),
                record.orphanCount(),
                record.snapshotAt(),
                record.createdAt());
    }

    /**
     * 将问题记录转换为管理视图。
     *
     * @param record 问题记录
     * @return 问题视图
     */
    private StorageIssueView toIssueView(StorageIssueRecord record) {
        return new StorageIssueView(
                record.id(),
                record.scanId(),
                record.issueType(),
                record.storageType(),
                record.bucket(),
                record.objectKey(),
                record.objectSize(),
                record.resourceModule(),
                record.resourceType(),
                record.resourceId(),
                record.status(),
                record.resolutionNote(),
                record.resolvedByUserId(),
                record.resolvedAt(),
                record.createdAt(),
                record.updatedAt());
    }

    /**
     * 将清理申请记录转换为管理视图。
     *
     * @param record 清理申请记录
     * @return 清理申请视图
     */
    private StorageCleanupView toCleanupView(
            StorageCleanupRecord record) {
        return new StorageCleanupView(
                record.id(),
                record.storageIssueId(),
                record.status(),
                record.requestReason(),
                record.requestedByUserId(),
                record.decisionByUserId(),
                record.decisionNote(),
                record.decidedAt(),
                record.retentionUntil(),
                record.operationTaskId(),
                record.errorSummary(),
                record.executedAt(),
                record.createdAt(),
                record.updatedAt(),
                record.issueType(),
                record.bucket(),
                record.objectKey(),
                record.objectSize());
    }

    /**
     * 校验分页参数。
     *
     * @param page 页码
     * @param size 每页数量
     */
    private void validatePage(int page, int size) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) {
            throw invalidQuery("分页参数必须为正数且每页不能超过 100 条");
        }
    }

    /**
     * 校验分页参数并计算不会整数回绕的查询偏移。
     *
     * @param page 页码
     * @param size 每页数量
     * @return 查询偏移
     */
    private int paginationOffset(int page, int size) {
        validatePage(page, size);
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
     * 规范化必填枚举文本。
     *
     * @param value 原始文本
     * @return 大写枚举文本
     */
    private String normalizeRequired(String value) {
        String normalized = normalizeOptionalUpper(value);
        return normalized == null ? "" : normalized;
    }

    /**
     * 规范化可选枚举文本。
     *
     * @param value 原始文本
     * @return 大写枚举文本或空
     */
    private String normalizeOptionalUpper(String value) {
        String normalized = normalizeOptional(value);
        return normalized == null
                ? null
                : normalized.toUpperCase(Locale.ROOT);
    }

    /**
     * 规范化可选文本。
     *
     * @param value 原始文本
     * @return 去除首尾空白的文本或空
     */
    private String normalizeOptional(String value) {
        return value == null || value.isBlank()
                ? null
                : value.trim();
    }

    /**
     * 序列化非敏感任务参数。
     *
     * @param value 任务参数
     * @return JSON 文本
     */
    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("存储治理任务参数序列化失败", exception);
        }
    }

    /**
     * 创建扫描参数错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException invalidScan(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "storage-scan-invalid",
                "存储扫描参数无效",
                detail);
    }

    /**
     * 创建列表查询错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException invalidQuery(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "storage-query-invalid",
                "存储治理查询无效",
                detail);
    }

    /**
     * 创建清理参数错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException invalidCleanup(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "storage-cleanup-invalid",
                "存储清理参数无效",
                detail);
    }

    /**
     * 创建清理状态冲突错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException cleanupConflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "storage-cleanup-conflict",
                "存储清理操作冲突",
                detail);
    }

    /**
     * 创建清理申请不存在错误。
     *
     * @return 业务错误
     */
    private HaozGptProblemException cleanupNotFound() {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "storage-cleanup-not-found",
                "存储清理资源不存在",
                "指定的存储问题或清理申请不存在");
    }

    public record StorageScanCommand(
            String scanType,
            String bucket,
            String objectPrefix) {
    }

    public record CleanupApprovalCommand(
            boolean approved,
            String decisionNote,
            Integer retentionDays) {
    }

    public record StorageScanView(
            long id,
            long operationTaskId,
            String scanType,
            String storageType,
            String bucket,
            String objectPrefix,
            String manifestBucket,
            String manifestObjectKey,
            String manifestHash,
            long objectCount,
            long totalSize,
            long referenceCount,
            long missingCount,
            long orphanCount,
            OffsetDateTime snapshotAt,
            OffsetDateTime createdAt) {
    }

    public record StorageIssueView(
            long id,
            long scanId,
            String issueType,
            String storageType,
            String bucket,
            String objectKey,
            Long objectSize,
            String resourceModule,
            String resourceType,
            String resourceId,
            String status,
            String resolutionNote,
            Long resolvedByUserId,
            OffsetDateTime resolvedAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record StorageCleanupView(
            long id,
            long storageIssueId,
            String status,
            String requestReason,
            long requestedByUserId,
            Long decisionByUserId,
            String decisionNote,
            OffsetDateTime decidedAt,
            OffsetDateTime retentionUntil,
            Long operationTaskId,
            String errorSummary,
            OffsetDateTime executedAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            String issueType,
            String bucket,
            String objectKey,
            Long objectSize) {
    }

    public record PageView<T>(
            int page,
            int size,
            long total,
            long totalPages,
            List<T> items) {
    }
}
