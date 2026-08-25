package com.haozgpt.module.system.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 保存 System 自有的存储扫描、问题和清理审批状态。
 */
@Repository
public class StorageGovernanceRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建存储治理仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public StorageGovernanceRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 创建一条等待 Worker 执行的存储扫描记录。
     *
     * @param operationTaskId 运维任务主键
     * @param scanType 扫描类型
     * @param bucket 扫描 Bucket
     * @param objectPrefix 可选对象前缀
     * @return 扫描主键
     */
    public long createScan(
            long operationTaskId,
            String scanType,
            String bucket,
            String objectPrefix) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_scan (
                            operation_task_id, scan_type, bucket,
                            object_prefix
                        )
                        VALUES (
                            :operationTaskId, :scanType, :bucket,
                            :objectPrefix
                        )
                        RETURNING id
                        """)
                .param("operationTaskId", operationTaskId)
                .param("scanType", scanType)
                .param("bucket", bucket, java.sql.Types.VARCHAR)
                .param(
                        "objectPrefix",
                        objectPrefix,
                        java.sql.Types.VARCHAR)
                .query(Long.class)
                .single();
    }

    /**
     * 在当前租约仍有效时保存扫描汇总和异常问题。
     *
     * @param scanId 扫描主键
     * @param operationTaskId 运维任务主键
     * @param workerId 当前 Worker 标识
     * @param manifestBucket 清单 Bucket
     * @param manifestObjectKey 清单对象 Key
     * @param manifestHash 清单哈希
     * @param objectCount 对象数量
     * @param totalSize 对象总字节数
     * @param referenceCount 有效引用数量
     * @param missingCount 缺失问题数量
     * @param orphanCount 孤儿问题数量
     * @param snapshotAt 快照时间
     * @param issues 异常问题
     * @return 是否成功保存
     */
    @Transactional
    public boolean completeScan(
            long scanId,
            long operationTaskId,
            String workerId,
            String manifestBucket,
            String manifestObjectKey,
            String manifestHash,
            long objectCount,
            long totalSize,
            long referenceCount,
            long missingCount,
            long orphanCount,
            Instant snapshotAt,
            List<StorageIssueDraft> issues) {
        OffsetDateTime snapshotTime =
                snapshotAt.atOffset(ZoneOffset.UTC);
        boolean eligibleTask = jdbcClient.sql(
                        """
                        SELECT id
                        FROM sys_operation_task
                        WHERE id = :operationTaskId
                          AND task_type = 'STORAGE_SCAN'
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND lease_until >= :snapshotAt
                          AND cancel_requested_at IS NULL
                        FOR UPDATE
                        """)
                .param("operationTaskId", operationTaskId)
                .param("workerId", workerId)
                .param("snapshotAt", snapshotTime)
                .query(Long.class)
                .optional()
                .isPresent();
        if (!eligibleTask) {
            return false;
        }
        int updated = jdbcClient.sql(
                        """
                        UPDATE sys_storage_scan scan
                        SET manifest_bucket = :manifestBucket,
                            manifest_object_key = :manifestObjectKey,
                            manifest_hash = :manifestHash,
                            object_count = :objectCount,
                            total_size = :totalSize,
                            reference_count = :referenceCount,
                            missing_count = :missingCount,
                            orphan_count = :orphanCount,
                            snapshot_at = :snapshotAt
                        WHERE scan.id = :scanId
                          AND scan.operation_task_id = :operationTaskId
                          AND scan.snapshot_at IS NULL
                        """)
                .param("scanId", scanId)
                .param("operationTaskId", operationTaskId)
                .param("manifestBucket", manifestBucket)
                .param("manifestObjectKey", manifestObjectKey)
                .param("manifestHash", manifestHash)
                .param("objectCount", objectCount)
                .param("totalSize", totalSize)
                .param("referenceCount", referenceCount)
                .param("missingCount", missingCount)
                .param("orphanCount", orphanCount)
                .param("snapshotAt", snapshotTime)
                .update();
        if (updated == 0) {
            return false;
        }
        issues.forEach(issue -> insertIssue(scanId, issue));
        int completedTask = jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET status = 'SUCCEEDED',
                            stage = 'COMPLETED',
                            progress_current = :objectCount,
                            progress_total = :objectCount,
                            result_summary = JSONB_BUILD_OBJECT(
                                'scanId', :scanId,
                                'objectCount', :objectCount,
                                'referenceCount', :referenceCount,
                                'missingCount', :missingCount,
                                'orphanCount', :orphanCount
                            ),
                            claimed_at = NULL,
                            lease_until = NULL,
                            heartbeat_at = NULL,
                            worker_id = NULL,
                            error_summary = NULL,
                            completed_at = :snapshotAt,
                            updated_at = :snapshotAt
                        WHERE id = :operationTaskId
                          AND task_type = 'STORAGE_SCAN'
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND lease_until >= :snapshotAt
                          AND cancel_requested_at IS NULL
                        """)
                .param("operationTaskId", operationTaskId)
                .param("workerId", workerId)
                .param("scanId", scanId)
                .param("objectCount", objectCount)
                .param("referenceCount", referenceCount)
                .param("missingCount", missingCount)
                .param("orphanCount", orphanCount)
                .param("snapshotAt", snapshotTime)
                .update();
        if (completedTask != 1) {
            throw new IllegalStateException("扫描任务终态写入失败");
        }
        return true;
    }

    /**
     * 分页查询存储扫描历史。
     *
     * @param offset 起始偏移
     * @param limit 每页数量
     * @return 扫描分页
     */
    public StoragePage<StorageScanRecord> findScans(
            int offset,
            int limit) {
        List<StorageScanRecord> items = jdbcClient.sql(
                        """
                        SELECT id, operation_task_id, scan_type,
                               storage_type, bucket, object_prefix,
                               manifest_bucket, manifest_object_key,
                               manifest_hash, object_count, total_size,
                               reference_count, missing_count, orphan_count,
                               snapshot_at, created_at
                        FROM sys_storage_scan
                        ORDER BY created_at DESC, id DESC
                        OFFSET :offset
                        LIMIT :limit
                        """)
                .param("offset", offset)
                .param("limit", limit)
                .query(this::mapScan)
                .list();
        long total = jdbcClient.sql(
                        "SELECT COUNT(*) FROM sys_storage_scan")
                .query(Long.class)
                .single();
        return new StoragePage<>(items, total);
    }

    /**
     * 按运维任务查询扫描记录。
     *
     * @param operationTaskId 运维任务主键
     * @return 扫描记录
     */
    public Optional<StorageScanRecord> findScanByTaskId(
            long operationTaskId) {
        return jdbcClient.sql(
                        """
                        SELECT id, operation_task_id, scan_type,
                               storage_type, bucket, object_prefix,
                               manifest_bucket, manifest_object_key,
                               manifest_hash, object_count, total_size,
                               reference_count, missing_count, orphan_count,
                               snapshot_at, created_at
                        FROM sys_storage_scan
                        WHERE operation_task_id = :operationTaskId
                        """)
                .param("operationTaskId", operationTaskId)
                .query(this::mapScan)
                .optional();
    }

    /**
     * 按类型和状态分页查询存储问题。
     *
     * @param issueType 可选问题类型
     * @param status 可选问题状态
     * @param offset 起始偏移
     * @param limit 每页数量
     * @return 问题分页
     */
    public StoragePage<StorageIssueRecord> findIssues(
            String issueType,
            String status,
            int offset,
            int limit) {
        List<StorageIssueRecord> items = jdbcClient.sql(
                        """
                        SELECT id, scan_id, issue_type, storage_type,
                               bucket, object_key, object_size,
                               resource_module, resource_type, resource_id,
                               status, resolution_note, resolved_by_user_id,
                               resolved_at, created_at, updated_at
                        FROM sys_storage_issue
                        WHERE (
                            CAST(:issueType AS VARCHAR) IS NULL
                            OR issue_type = :issueType
                        )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                        )
                        ORDER BY updated_at DESC, id DESC
                        OFFSET :offset
                        LIMIT :limit
                        """)
                .param(
                        "issueType",
                        issueType,
                        java.sql.Types.VARCHAR)
                .param("status", status, java.sql.Types.VARCHAR)
                .param("offset", offset)
                .param("limit", limit)
                .query(this::mapIssue)
                .list();
        long total = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM sys_storage_issue
                        WHERE (
                            CAST(:issueType AS VARCHAR) IS NULL
                            OR issue_type = :issueType
                        )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                        )
                        """)
                .param(
                        "issueType",
                        issueType,
                        java.sql.Types.VARCHAR)
                .param("status", status, java.sql.Types.VARCHAR)
                .query(Long.class)
                .single();
        return new StoragePage<>(items, total);
    }

    /**
     * 按主键查询一条存储问题。
     *
     * @param issueId 问题主键
     * @return 存储问题
     */
    public Optional<StorageIssueRecord> findIssue(long issueId) {
        return jdbcClient.sql(
                        """
                        SELECT id, scan_id, issue_type, storage_type,
                               bucket, object_key, object_size,
                               resource_module, resource_type, resource_id,
                               status, resolution_note, resolved_by_user_id,
                               resolved_at, created_at, updated_at
                        FROM sys_storage_issue
                        WHERE id = :issueId
                        """)
                .param("issueId", issueId)
                .query(this::mapIssue)
                .optional();
    }

    /**
     * 为开放孤儿问题创建一条活动清理申请，重复申请返回现有记录。
     *
     * @param storageIssueId 存储问题主键
     * @param requestReason 申请原因
     * @param administratorId 申请管理员主键
     * @return 当前活动申请，问题状态不允许时为空
     */
    @Transactional
    public Optional<StorageCleanupRecord> createCleanupRequest(
            long storageIssueId,
            String requestReason,
            long administratorId) {
        Optional<StorageCleanupRecord> existing =
                findActiveCleanup(storageIssueId);
        if (existing.isPresent()) {
            return existing;
        }
        int issueUpdated = jdbcClient.sql(
                        """
                        UPDATE sys_storage_issue
                        SET status = 'CLEANUP_REQUESTED',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :storageIssueId
                          AND issue_type = 'ORPHAN'
                          AND status = 'OPEN'
                        """)
                .param("storageIssueId", storageIssueId)
                .update();
        if (issueUpdated == 0) {
            return findActiveCleanup(storageIssueId);
        }
        long cleanupId = jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_cleanup_request (
                            storage_issue_id, request_reason,
                            requested_by_user_id
                        )
                        VALUES (
                            :storageIssueId, :requestReason,
                            :administratorId
                        )
                        RETURNING id
                        """)
                .param("storageIssueId", storageIssueId)
                .param("requestReason", requestReason)
                .param("administratorId", administratorId)
                .query(Long.class)
                .single();
        return findCleanup(cleanupId);
    }

    /**
     * 批准待审批申请并关联保留期结束后可领取的清理任务。
     *
     * @param cleanupId 清理申请主键
     * @param administratorId 审批管理员主键
     * @param decisionNote 可选审批备注
     * @param retentionUntil 保留截止时间
     * @param operationTaskId 清理运维任务主键
     * @param decidedAt 审批时间
     * @return 是否完成状态转换
     */
    public boolean approveCleanup(
            long cleanupId,
            long administratorId,
            String decisionNote,
            Instant retentionUntil,
            long operationTaskId,
            Instant decidedAt) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_storage_cleanup_request
                        SET status = 'WAITING_RETENTION',
                            decision_by_user_id = :administratorId,
                            decision_note = :decisionNote,
                            decided_at = :decidedAt,
                            retention_until = :retentionUntil,
                            operation_task_id = :operationTaskId,
                            error_summary = NULL,
                            updated_at = :decidedAt
                        WHERE id = :cleanupId
                          AND status = 'PENDING'
                        """)
                .param("cleanupId", cleanupId)
                .param("administratorId", administratorId)
                .param(
                        "decisionNote",
                        decisionNote,
                        java.sql.Types.VARCHAR)
                .param(
                        "decidedAt",
                        decidedAt.atOffset(ZoneOffset.UTC))
                .param(
                        "retentionUntil",
                        retentionUntil.atOffset(ZoneOffset.UTC))
                .param("operationTaskId", operationTaskId)
                .update() == 1;
    }

    /**
     * 拒绝待审批申请并把孤儿问题恢复为开放状态。
     *
     * @param cleanupId 清理申请主键
     * @param administratorId 审批管理员主键
     * @param decisionNote 可选审批备注
     * @param decidedAt 审批时间
     * @return 是否完成状态转换
     */
    @Transactional
    public boolean rejectCleanup(
            long cleanupId,
            long administratorId,
            String decisionNote,
            Instant decidedAt) {
        OffsetDateTime decidedTime =
                decidedAt.atOffset(ZoneOffset.UTC);
        Long issueId = jdbcClient.sql(
                        """
                        UPDATE sys_storage_cleanup_request
                        SET status = 'REJECTED',
                            decision_by_user_id = :administratorId,
                            decision_note = :decisionNote,
                            decided_at = :decidedAt,
                            retention_until = NULL,
                            operation_task_id = NULL,
                            updated_at = :decidedAt
                        WHERE id = :cleanupId
                          AND status = 'PENDING'
                        RETURNING storage_issue_id
                        """)
                .param("cleanupId", cleanupId)
                .param("administratorId", administratorId)
                .param(
                        "decisionNote",
                        decisionNote,
                        java.sql.Types.VARCHAR)
                .param("decidedAt", decidedTime)
                .query(Long.class)
                .optional()
                .orElse(null);
        if (issueId == null) {
            return false;
        }
        jdbcClient.sql(
                        """
                        UPDATE sys_storage_issue
                        SET status = 'OPEN',
                            updated_at = :decidedAt
                        WHERE id = :issueId
                          AND status = 'CLEANUP_REQUESTED'
                        """)
                .param("issueId", issueId)
                .param("decidedAt", decidedTime)
                .update();
        return true;
    }

    /**
     * 由当前租约 Worker 原子收敛清理任务、申请和问题的失败状态。
     *
     * @param cleanupId 清理申请主键
     * @param operationTaskId 运维任务主键
     * @param workerId 当前 Worker 标识
     * @param stage 失败阶段
     * @param errorSummary 稳定脱敏错误摘要
     * @param failedAt 失败时间
     * @param issueResolved 问题是否因对象重新被引用而解决
     * @return 是否完成全部状态转换
     */
    public boolean failCleanup(
            long cleanupId,
            long operationTaskId,
            String workerId,
            String stage,
            String errorSummary,
            Instant failedAt,
            boolean issueResolved) {
        OffsetDateTime failedTime = failedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        WITH eligible_cleanup AS MATERIALIZED (
                            SELECT task.id AS task_id,
                                   cleanup.id AS cleanup_id,
                                   issue.id AS issue_id
                            FROM sys_operation_task task
                            JOIN sys_storage_cleanup_request cleanup
                              ON cleanup.operation_task_id = task.id
                            JOIN sys_storage_issue issue
                              ON issue.id = cleanup.storage_issue_id
                            WHERE task.id = :operationTaskId
                              AND task.task_type = 'STORAGE_CLEANUP'
                              AND task.status = 'RUNNING'
                              AND task.worker_id = :workerId
                              AND task.lease_until >= :failedAt
                              AND task.cancel_requested_at IS NULL
                              AND cleanup.id = :cleanupId
                              AND cleanup.status = 'RUNNING'
                            FOR UPDATE OF task, cleanup, issue
                        ),
                        failed_cleanup AS (
                            UPDATE sys_storage_cleanup_request cleanup
                            SET status = 'FAILED',
                                error_summary = :errorSummary,
                                executed_at = NULL,
                                updated_at = :failedAt
                            FROM eligible_cleanup eligible
                            WHERE cleanup.id = eligible.cleanup_id
                            RETURNING cleanup.id
                        ),
                        updated_issue AS (
                            UPDATE sys_storage_issue issue
                            SET status = :issueStatus,
                                resolution_note = :resolutionNote,
                                resolved_at = :resolvedAt,
                                updated_at = :failedAt
                            FROM eligible_cleanup eligible,
                                 failed_cleanup
                            WHERE issue.id = eligible.issue_id
                            RETURNING issue.id
                        )
                        UPDATE sys_operation_task task
                        SET status = 'FAILED',
                            stage = :stage,
                            claimed_at = NULL,
                            lease_until = NULL,
                            heartbeat_at = NULL,
                            worker_id = NULL,
                            error_summary = :errorSummary,
                            completed_at = :failedAt,
                            updated_at = :failedAt
                        FROM eligible_cleanup eligible,
                             updated_issue
                        WHERE task.id = eligible.task_id
                        """)
                .param("cleanupId", cleanupId)
                .param("operationTaskId", operationTaskId)
                .param("workerId", workerId)
                .param("stage", stage)
                .param("errorSummary", errorSummary)
                .param("failedAt", failedTime)
                .param(
                        "issueStatus",
                        issueResolved ? "RESOLVED" : "OPEN")
                .param(
                        "resolutionNote",
                        issueResolved
                                ? "对象已重新被业务引用，未执行删除"
                                : null,
                        java.sql.Types.VARCHAR)
                .param(
                        "resolvedAt",
                        issueResolved ? failedTime : null,
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .update() == 1;
    }

    /**
     * 按状态分页查询清理申请。
     *
     * @param status 可选申请状态
     * @param offset 起始偏移
     * @param limit 每页数量
     * @return 清理申请分页
     */
    public StoragePage<StorageCleanupRecord> findCleanups(
            String status,
            int offset,
            int limit) {
        List<StorageCleanupRecord> items = jdbcClient.sql(
                        cleanupSelect()
                                + """
                                 WHERE (
                                     CAST(:status AS VARCHAR) IS NULL
                                     OR cleanup.status = :status
                                 )
                                 ORDER BY cleanup.updated_at DESC,
                                          cleanup.id DESC
                                 OFFSET :offset
                                 LIMIT :limit
                                 """)
                .param("status", status, java.sql.Types.VARCHAR)
                .param("offset", offset)
                .param("limit", limit)
                .query(this::mapCleanup)
                .list();
        long total = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM sys_storage_cleanup_request
                        WHERE (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                        )
                        """)
                .param("status", status, java.sql.Types.VARCHAR)
                .query(Long.class)
                .single();
        return new StoragePage<>(items, total);
    }

    /**
     * 查询 System 当前仍有效的清单和归档对象引用。
     *
     * @return System 自有对象引用
     */
    public List<SystemStorageReference> findSystemStorageReferences() {
        return jdbcClient.sql(
                        """
                        SELECT 'STORAGE_SCAN_MANIFEST' AS resource_type,
                               scan.id::VARCHAR AS resource_id,
                               scan.storage_type,
                               scan.manifest_bucket AS bucket,
                               scan.manifest_object_key AS object_key,
                               NULL::BIGINT AS object_size
                        FROM sys_storage_scan scan
                        JOIN sys_operation_task task
                          ON task.id = scan.operation_task_id
                        WHERE task.status = 'SUCCEEDED'
                          AND scan.snapshot_at IS NOT NULL
                          AND scan.manifest_bucket IS NOT NULL
                          AND scan.manifest_object_key IS NOT NULL
                        UNION ALL
                        SELECT 'ARCHIVE_BATCH_MANIFEST',
                               batch.id::VARCHAR,
                               policy.storage_type,
                               batch.manifest_bucket,
                               batch.manifest_object_key,
                               NULL::BIGINT
                        FROM sys_archive_batch batch
                        JOIN sys_archive_policy policy
                          ON policy.id = batch.policy_id
                        WHERE batch.status IN (
                            'VERIFIED', 'PURGING', 'SUCCEEDED'
                        )
                          AND batch.manifest_bucket IS NOT NULL
                          AND batch.manifest_object_key IS NOT NULL
                        UNION ALL
                        SELECT 'ARCHIVE_ITEM_OBJECT',
                               item.id::VARCHAR,
                               policy.storage_type,
                               policy.archive_bucket,
                               item.archive_object_key,
                               item.payload_size
                        FROM sys_archive_item item
                        JOIN sys_archive_batch batch
                          ON batch.id = item.batch_id
                        JOIN sys_archive_policy policy
                          ON policy.id = batch.policy_id
                        ORDER BY resource_type, resource_id
                        """)
                .query((resultSet, rowNumber) ->
                        new SystemStorageReference(
                                resultSet.getString("resource_type"),
                                resultSet.getString("resource_id"),
                                resultSet.getString("storage_type"),
                                resultSet.getString("bucket"),
                                resultSet.getString("object_key"),
                                resultSet.getObject(
                                        "object_size",
                                        Long.class)))
                .list();
    }

    /**
     * 插入一条扫描异常问题。
     *
     * @param scanId 扫描主键
     * @param issue 问题内容
     */
    private void insertIssue(
            long scanId,
            StorageIssueDraft issue) {
        jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_issue (
                            scan_id, issue_type, bucket, object_key,
                            object_size, resource_module, resource_type,
                            resource_id
                        )
                        VALUES (
                            :scanId, :issueType, :bucket, :objectKey,
                            :objectSize, :resourceModule, :resourceType,
                            :resourceId
                        )
                        """)
                .param("scanId", scanId)
                .param("issueType", issue.issueType())
                .param("bucket", issue.bucket())
                .param("objectKey", issue.objectKey())
                .param(
                        "objectSize",
                        issue.objectSize(),
                        java.sql.Types.BIGINT)
                .param(
                        "resourceModule",
                        issue.resourceModule(),
                        java.sql.Types.VARCHAR)
                .param(
                        "resourceType",
                        issue.resourceType(),
                        java.sql.Types.VARCHAR)
                .param(
                        "resourceId",
                        issue.resourceId(),
                        java.sql.Types.VARCHAR)
                .update();
    }

    /**
     * 查询一条活动清理申请。
     *
     * @param storageIssueId 存储问题主键
     * @return 活动清理申请
     */
    private Optional<StorageCleanupRecord> findActiveCleanup(
            long storageIssueId) {
        return jdbcClient.sql(
                        cleanupSelect()
                                + """
                                 WHERE cleanup.storage_issue_id =
                                       :storageIssueId
                                   AND cleanup.status IN (
                                       'PENDING', 'APPROVED',
                                       'WAITING_RETENTION', 'RUNNING'
                                   )
                                 ORDER BY cleanup.id DESC
                                 LIMIT 1
                                 """)
                .param("storageIssueId", storageIssueId)
                .query(this::mapCleanup)
                .optional();
    }

    /**
     * 按主键查询清理申请。
     *
     * @param cleanupId 清理申请主键
     * @return 清理申请
     */
    public Optional<StorageCleanupRecord> findCleanup(long cleanupId) {
        return jdbcClient.sql(
                        cleanupSelect()
                                + " WHERE cleanup.id = :cleanupId")
                .param("cleanupId", cleanupId)
                .query(this::mapCleanup)
                .optional();
    }

    /**
     * 按运维任务查询清理申请。
     *
     * @param operationTaskId 运维任务主键
     * @return 清理申请
     */
    public Optional<StorageCleanupRecord> findCleanupByTaskId(
            long operationTaskId) {
        return jdbcClient.sql(
                        cleanupSelect()
                                + """
                                 WHERE cleanup.operation_task_id =
                                       :operationTaskId
                                 """)
                .param("operationTaskId", operationTaskId)
                .query(this::mapCleanup)
                .optional();
    }

    /**
     * 在保留期已到且任务租约有效时将清理申请转为运行中。
     *
     * @param cleanupId 清理申请主键
     * @param operationTaskId 运维任务主键
     * @param workerId 当前 Worker 标识
     * @param now 当前时间
     * @return 是否进入运行中
     */
    public boolean markCleanupRunning(
            long cleanupId,
            long operationTaskId,
            String workerId,
            Instant now) {
        OffsetDateTime currentTime = now.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_storage_cleanup_request cleanup
                        SET status = 'RUNNING',
                            error_summary = NULL,
                            updated_at = :now
                        WHERE cleanup.id = :cleanupId
                          AND cleanup.operation_task_id = :operationTaskId
                          AND cleanup.status IN (
                              'WAITING_RETENTION', 'RUNNING'
                          )
                          AND cleanup.retention_until <= :now
                          AND EXISTS (
                              SELECT 1
                              FROM sys_operation_task task
                              WHERE task.id = :operationTaskId
                                AND task.status = 'RUNNING'
                                AND task.worker_id = :workerId
                                AND task.lease_until >= :now
                                AND task.cancel_requested_at IS NULL
                          )
                        """)
                .param("cleanupId", cleanupId)
                .param("operationTaskId", operationTaskId)
                .param("workerId", workerId)
                .param("now", currentTime)
                .update() == 1;
    }

    /**
     * 在删除对象前原子建立不可取消栅栏。
     *
     * @param cleanupId 清理申请主键
     * @param operationTaskId 运维任务主键
     * @param workerId 当前 Worker 标识
     * @param now 当前时间
     * @return 是否取得删除执行权
     */
    public boolean markCleanupDeleting(
            long cleanupId,
            long operationTaskId,
            String workerId,
            Instant now) {
        OffsetDateTime currentTime = now.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_operation_task task
                        SET stage = 'DELETING',
                            updated_at = :now
                        WHERE task.id = :operationTaskId
                          AND task.task_type = 'STORAGE_CLEANUP'
                          AND task.status = 'RUNNING'
                          AND task.worker_id = :workerId
                          AND task.lease_until >= :now
                          AND task.cancel_requested_at IS NULL
                          AND EXISTS (
                              SELECT 1
                              FROM sys_storage_cleanup_request cleanup
                              WHERE cleanup.id = :cleanupId
                                AND cleanup.operation_task_id =
                                    :operationTaskId
                                AND cleanup.status = 'RUNNING'
                          )
                        """)
                .param("cleanupId", cleanupId)
                .param("operationTaskId", operationTaskId)
                .param("workerId", workerId)
                .param("now", currentTime)
                .update() == 1;
    }

    /**
     * 在当前任务租约有效时原子完成清理申请、孤儿问题和运维任务。
     *
     * @param cleanupId 清理申请主键
     * @param operationTaskId 运维任务主键
     * @param workerId 当前 Worker 标识
     * @param resultSummaryJson 脱敏结果 JSON
     * @param completedAt 删除完成时间
     * @return 是否完成状态转换
     */
    public boolean completeCleanup(
            long cleanupId,
            long operationTaskId,
            String workerId,
            String resultSummaryJson,
            Instant completedAt) {
        OffsetDateTime completedTime =
                completedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        WITH eligible_task AS MATERIALIZED (
                            SELECT id
                            FROM sys_operation_task
                            WHERE id = :operationTaskId
                              AND task_type = 'STORAGE_CLEANUP'
                              AND status = 'RUNNING'
                              AND stage = 'DELETING'
                              AND worker_id = :workerId
                              AND lease_until >= :completedAt
                              AND cancel_requested_at IS NULL
                            FOR UPDATE
                        ),
                        completed_cleanup AS (
                            UPDATE sys_storage_cleanup_request cleanup
                            SET status = 'SUCCEEDED',
                                error_summary = NULL,
                                executed_at = :completedAt,
                                updated_at = :completedAt
                            WHERE cleanup.id = :cleanupId
                              AND cleanup.operation_task_id =
                                  :operationTaskId
                              AND cleanup.status = 'RUNNING'
                              AND EXISTS (
                                  SELECT 1 FROM eligible_task
                              )
                            RETURNING cleanup.storage_issue_id
                        ),
                        resolved_issue AS (
                            UPDATE sys_storage_issue issue
                            SET status = 'RESOLVED',
                                resolution_note =
                                    '孤儿对象已按审批删除',
                                resolved_at = :completedAt,
                                updated_at = :completedAt
                            WHERE issue.id IN (
                                SELECT storage_issue_id
                                FROM completed_cleanup
                            )
                            RETURNING issue.id
                        )
                        UPDATE sys_operation_task task
                        SET status = 'SUCCEEDED',
                            stage = 'COMPLETED',
                            progress_current = 1,
                            progress_total = 1,
                            result_summary = CAST(
                                :resultSummaryJson AS JSONB
                            ),
                            claimed_at = NULL,
                            lease_until = NULL,
                            heartbeat_at = NULL,
                            worker_id = NULL,
                            error_summary = NULL,
                            completed_at = :completedAt,
                            updated_at = :completedAt
                        WHERE task.id IN (
                            SELECT id FROM eligible_task
                        )
                          AND EXISTS (
                              SELECT 1 FROM resolved_issue
                          )
                        """)
                .param("cleanupId", cleanupId)
                .param("operationTaskId", operationTaskId)
                .param("workerId", workerId)
                .param("resultSummaryJson", resultSummaryJson)
                .param("completedAt", completedTime)
                .update() == 1;
    }

    /**
     * 返回清理申请与问题对象的公共查询字段。
     *
     * @return 公共查询 SQL
     */
    private String cleanupSelect() {
        return """
                SELECT cleanup.id, cleanup.storage_issue_id,
                       cleanup.status, cleanup.request_reason,
                       cleanup.requested_by_user_id,
                       cleanup.decision_by_user_id,
                       cleanup.decision_note, cleanup.decided_at,
                       cleanup.retention_until,
                       cleanup.operation_task_id,
                       cleanup.error_summary, cleanup.executed_at,
                       cleanup.created_at, cleanup.updated_at,
                       issue.issue_type, issue.bucket, issue.object_key,
                       issue.object_size
                FROM sys_storage_cleanup_request cleanup
                JOIN sys_storage_issue issue
                  ON issue.id = cleanup.storage_issue_id
                """;
    }

    /**
     * 将查询行映射为扫描记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 扫描记录
     * @throws SQLException 字段读取失败
     */
    private StorageScanRecord mapScan(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new StorageScanRecord(
                resultSet.getLong("id"),
                resultSet.getLong("operation_task_id"),
                resultSet.getString("scan_type"),
                resultSet.getString("storage_type"),
                resultSet.getString("bucket"),
                resultSet.getString("object_prefix"),
                resultSet.getString("manifest_bucket"),
                resultSet.getString("manifest_object_key"),
                resultSet.getString("manifest_hash"),
                resultSet.getLong("object_count"),
                resultSet.getLong("total_size"),
                resultSet.getLong("reference_count"),
                resultSet.getLong("missing_count"),
                resultSet.getLong("orphan_count"),
                resultSet.getObject("snapshot_at", OffsetDateTime.class),
                resultSet.getObject("created_at", OffsetDateTime.class));
    }

    /**
     * 将查询行映射为问题记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 问题记录
     * @throws SQLException 字段读取失败
     */
    private StorageIssueRecord mapIssue(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new StorageIssueRecord(
                resultSet.getLong("id"),
                resultSet.getLong("scan_id"),
                resultSet.getString("issue_type"),
                resultSet.getString("storage_type"),
                resultSet.getString("bucket"),
                resultSet.getString("object_key"),
                resultSet.getObject("object_size", Long.class),
                resultSet.getString("resource_module"),
                resultSet.getString("resource_type"),
                resultSet.getString("resource_id"),
                resultSet.getString("status"),
                resultSet.getString("resolution_note"),
                resultSet.getObject("resolved_by_user_id", Long.class),
                resultSet.getObject("resolved_at", OffsetDateTime.class),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 将查询行映射为清理申请记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 清理申请记录
     * @throws SQLException 字段读取失败
     */
    private StorageCleanupRecord mapCleanup(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new StorageCleanupRecord(
                resultSet.getLong("id"),
                resultSet.getLong("storage_issue_id"),
                resultSet.getString("status"),
                resultSet.getString("request_reason"),
                resultSet.getLong("requested_by_user_id"),
                resultSet.getObject("decision_by_user_id", Long.class),
                resultSet.getString("decision_note"),
                resultSet.getObject("decided_at", OffsetDateTime.class),
                resultSet.getObject(
                        "retention_until",
                        OffsetDateTime.class),
                resultSet.getObject("operation_task_id", Long.class),
                resultSet.getString("error_summary"),
                resultSet.getObject("executed_at", OffsetDateTime.class),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class),
                resultSet.getString("issue_type"),
                resultSet.getString("bucket"),
                resultSet.getString("object_key"),
                resultSet.getObject("object_size", Long.class));
    }

    public record StorageIssueDraft(
            String issueType,
            String bucket,
            String objectKey,
            Long objectSize,
            String resourceModule,
            String resourceType,
            String resourceId) {
    }

    public record StorageScanRecord(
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

    public record StorageIssueRecord(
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

    public record StorageCleanupRecord(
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

    public record SystemStorageReference(
            String resourceType,
            String resourceId,
            String storageType,
            String bucket,
            String objectKey,
            Long size) {
    }

    public record StoragePage<T>(List<T> items, long total) {
    }
}
