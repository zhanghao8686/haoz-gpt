package com.haozgpt.module.system.repository;

import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchivePreview;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 保存归档策略、批次和归档项状态。
 */
@Repository
public class ArchiveRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建归档仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public ArchiveRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 创建归档策略并返回完整记录。
     *
     * @param name 策略名称
     * @param resourceType 资源类型
     * @param retentionDays 保留天数
     * @param executionMode 执行方式
     * @param scheduleCron 可选 Cron
     * @param selectionConfigJson 选择配置 JSON
     * @param storageType 存储类型
     * @param archiveBucket 归档 Bucket
     * @param archivePrefix 归档前缀
     * @param enabled 是否启用
     * @param administratorId 创建管理员
     * @param createdAt 创建时间
     * @return 已创建策略
     */
    public ArchivePolicyRecord createPolicy(
            String name,
            String resourceType,
            int retentionDays,
            String executionMode,
            String scheduleCron,
            String selectionConfigJson,
            String storageType,
            String archiveBucket,
            String archivePrefix,
            boolean enabled,
            long administratorId,
            Instant createdAt) {
        long id = jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_policy (
                            name, resource_type, retention_days,
                            execution_mode, schedule_cron,
                            selection_config, storage_type,
                            archive_bucket, archive_prefix, enabled,
                            created_by_user_id, created_at, updated_at
                        )
                        VALUES (
                            :name, :resourceType, :retentionDays,
                            :executionMode, :scheduleCron,
                            CAST(:selectionConfigJson AS JSONB),
                            :storageType, :archiveBucket, :archivePrefix,
                            :enabled, :administratorId, :createdAt, :createdAt
                        )
                        RETURNING id
                        """)
                .param("name", name)
                .param("resourceType", resourceType)
                .param("retentionDays", retentionDays)
                .param("executionMode", executionMode)
                .param(
                        "scheduleCron",
                        scheduleCron,
                        java.sql.Types.VARCHAR)
                .param("selectionConfigJson", selectionConfigJson)
                .param("storageType", storageType)
                .param("archiveBucket", archiveBucket)
                .param("archivePrefix", archivePrefix)
                .param("enabled", enabled)
                .param("administratorId", administratorId)
                .param(
                        "createdAt",
                        createdAt.atOffset(ZoneOffset.UTC))
                .query(Long.class)
                .single();
        return findPolicy(id).orElseThrow();
    }

    /**
     * 分页查询归档策略。
     *
     * @param offset 起始偏移
     * @param limit 每页数量
     * @return 策略分页
     */
    public ArchivePage<ArchivePolicyRecord> findPolicies(
            int offset,
            int limit) {
        List<ArchivePolicyRecord> items = jdbcClient.sql(
                        """
                        SELECT id, name, resource_type, retention_days,
                               execution_mode, schedule_cron,
                               selection_config::TEXT,
                               storage_type, archive_bucket, archive_prefix,
                               enabled, created_by_user_id,
                               created_at, updated_at
                        FROM sys_archive_policy
                        ORDER BY updated_at DESC, id DESC
                        OFFSET :offset
                        LIMIT :limit
                        """)
                .param("offset", offset)
                .param("limit", limit)
                .query(this::mapPolicy)
                .list();
        long total = jdbcClient.sql(
                        "SELECT COUNT(*) FROM sys_archive_policy")
                .query(Long.class)
                .single();
        return new ArchivePage<>(items, total);
    }

    /**
     * 按主键查询归档策略。
     *
     * @param policyId 策略主键
     * @return 归档策略
     */
    public Optional<ArchivePolicyRecord> findPolicy(long policyId) {
        return jdbcClient.sql(
                        """
                        SELECT id, name, resource_type, retention_days,
                               execution_mode, schedule_cron,
                               selection_config::TEXT,
                               storage_type, archive_bucket, archive_prefix,
                               enabled, created_by_user_id,
                               created_at, updated_at
                        FROM sys_archive_policy
                        WHERE id = :policyId
                        """)
                .param("policyId", policyId)
                .query(this::mapPolicy)
                .optional();
    }

    /**
     * 更新归档策略启停状态。
     *
     * @param policyId 策略主键
     * @param enabled 是否启用
     * @param updatedAt 更新时间
     * @return 是否完成状态更新
     */
    public boolean updatePolicyEnabled(
            long policyId,
            boolean enabled,
            Instant updatedAt) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_archive_policy
                        SET enabled = :enabled,
                            updated_at = :updatedAt
                        WHERE id = :policyId
                          AND enabled <> :enabled
                        """)
                .param("policyId", policyId)
                .param("enabled", enabled)
                .param(
                        "updatedAt",
                        updatedAt.atOffset(ZoneOffset.UTC))
                .update() == 1;
    }

    /**
     * 查询启用的定时归档策略。
     *
     * @param limit 最大返回数量
     * @return 定时归档策略
     */
    public List<ArchivePolicyRecord> findEnabledScheduledPolicies(
            int limit) {
        return jdbcClient.sql(
                        """
                        SELECT id, name, resource_type, retention_days,
                               execution_mode, schedule_cron,
                               selection_config::TEXT,
                               storage_type, archive_bucket, archive_prefix,
                               enabled, created_by_user_id,
                               created_at, updated_at
                        FROM sys_archive_policy
                        WHERE enabled = TRUE
                          AND execution_mode = 'SCHEDULED'
                        ORDER BY updated_at, id
                        LIMIT :limit
                        """)
                .param("limit", limit)
                .query(this::mapPolicy)
                .list();
    }

    /**
     * 使用更新时间游标原子领取一条到期定时策略。
     *
     * @param policyId 策略主键
     * @param expectedUpdatedAt 读取到的更新时间
     * @param scheduledAt 本次调度时间
     * @return 是否领取成功
     */
    public boolean claimScheduledPolicy(
            long policyId,
            OffsetDateTime expectedUpdatedAt,
            Instant scheduledAt) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_archive_policy policy
                        SET updated_at = :scheduledAt
                        WHERE policy.id = :policyId
                          AND policy.enabled = TRUE
                          AND policy.execution_mode = 'SCHEDULED'
                          AND policy.updated_at = :expectedUpdatedAt
                          AND NOT EXISTS (
                              SELECT 1
                              FROM sys_archive_batch batch
                              WHERE batch.policy_id = policy.id
                                AND batch.status IN (
                                    'APPROVED', 'EXPORTING',
                                    'VERIFIED', 'PURGING'
                                )
                          )
                        """)
                .param("policyId", policyId)
                .param("expectedUpdatedAt", expectedUpdatedAt)
                .param(
                        "scheduledAt",
                        scheduledAt.atOffset(ZoneOffset.UTC))
                .update() == 1;
    }

    /**
     * 保存一次归档预览批次。
     *
     * @param policyId 策略主键
     * @param preview 预览结果
     * @param administratorId 预览管理员
     * @param createdAt 批次创建时间
     * @return 已创建批次
     */
    public ArchiveBatchRecord createBatch(
            long policyId,
            ArchivePreview preview,
            long administratorId,
            Instant createdAt) {
        long id = jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_batch (
                            policy_id, range_start, range_end,
                            item_count, estimated_bytes,
                            created_by_user_id, created_at, updated_at
                        )
                        VALUES (
                            :policyId, :rangeStart, :rangeEnd,
                            :itemCount, :estimatedBytes,
                            :administratorId, :createdAt, :createdAt
                        )
                        RETURNING id
                        """)
                .param("policyId", policyId)
                .param(
                        "rangeStart",
                        toOffsetDateTime(preview.rangeStart()),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "rangeEnd",
                        toOffsetDateTime(preview.rangeEnd()),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("itemCount", preview.itemCount())
                .param("estimatedBytes", preview.estimatedBytes())
                .param("administratorId", administratorId)
                .param(
                        "createdAt",
                        createdAt.atOffset(ZoneOffset.UTC))
                .query(Long.class)
                .single();
        return findBatch(id).orElseThrow();
    }

    /**
     * 分页查询归档批次。
     *
     * @param policyId 可选策略主键
     * @param offset 起始偏移
     * @param limit 每页数量
     * @return 批次分页
     */
    public ArchivePage<ArchiveBatchRecord> findBatches(
            Long policyId,
            int offset,
            int limit) {
        List<ArchiveBatchRecord> items = jdbcClient.sql(
                        batchSelect("""
                                WHERE (
                                    CAST(:policyId AS BIGINT) IS NULL
                                    OR batch.policy_id = :policyId
                                )
                                ORDER BY batch.created_at DESC, batch.id DESC
                                OFFSET :offset
                                LIMIT :limit
                                """))
                .param("policyId", policyId, java.sql.Types.BIGINT)
                .param("offset", offset)
                .param("limit", limit)
                .query(this::mapBatch)
                .list();
        long total = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM sys_archive_batch
                        WHERE (
                            CAST(:policyId AS BIGINT) IS NULL
                            OR policy_id = :policyId
                        )
                        """)
                .param("policyId", policyId, java.sql.Types.BIGINT)
                .query(Long.class)
                .single();
        return new ArchivePage<>(items, total);
    }

    /**
     * 按主键查询归档批次及策略执行参数。
     *
     * @param batchId 批次主键
     * @return 归档批次
     */
    public Optional<ArchiveBatchRecord> findBatch(long batchId) {
        return jdbcClient.sql(batchSelect(
                        "WHERE batch.id = :batchId"))
                .param("batchId", batchId)
                .query(this::mapBatch)
                .optional();
    }

    /**
     * 分页查询归档批次条目。
     *
     * @param batchId 批次主键
     * @param offset 起始偏移
     * @param limit 每页数量
     * @return 归档项分页
     */
    public ArchivePage<ArchiveItemRecord> findItems(
            long batchId,
            int offset,
            int limit) {
        List<ArchiveItemRecord> items = jdbcClient.sql(
                        itemSelect("""
                                WHERE item.batch_id = :batchId
                                ORDER BY item.restore_order, item.id
                                OFFSET :offset
                                LIMIT :limit
                                """))
                .param("batchId", batchId)
                .param("offset", offset)
                .param("limit", limit)
                .query(this::mapItem)
                .list();
        long total = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM sys_archive_item
                        WHERE batch_id = :batchId
                        """)
                .param("batchId", batchId)
                .query(Long.class)
                .single();
        return new ArchivePage<>(items, total);
    }

    /**
     * 查询批次全部归档项并保持恢复顺序。
     *
     * @param batchId 批次主键
     * @return 全部归档项
     */
    public List<ArchiveItemRecord> findAllItems(long batchId) {
        return jdbcClient.sql(itemSelect("""
                        WHERE item.batch_id = :batchId
                        ORDER BY item.restore_order, item.id
                        """))
                .param("batchId", batchId)
                .query(this::mapItem)
                .list();
    }

    /**
     * 将预览批次批准并关联导出任务。
     *
     * @param batchId 批次主键
     * @param operationTaskId 运维任务主键
     * @param administratorId 批准管理员
     * @param approvedAt 批准时间
     * @return 是否完成状态转换
     */
    public boolean approveBatch(
            long batchId,
            long operationTaskId,
            long administratorId,
            Instant approvedAt) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_archive_batch
                        SET status = 'APPROVED',
                            operation_task_id = :operationTaskId,
                            approved_by_user_id = :administratorId,
                            approved_at = :approvedAt,
                            error_summary = NULL,
                            updated_at = :approvedAt
                        WHERE id = :batchId
                          AND status = 'PREVIEWED'
                          AND operation_task_id IS NULL
                        """)
                .param("batchId", batchId)
                .param("operationTaskId", operationTaskId)
                .param("administratorId", administratorId)
                .param(
                        "approvedAt",
                        approvedAt.atOffset(ZoneOffset.UTC))
                .update() == 1;
    }

    /**
     * 为已结束且清单已验证的批次关联新的恢复任务。
     *
     * @param batchId 批次主键
     * @param operationTaskId 恢复任务主键
     * @param updatedAt 更新时间
     * @return 是否完成关联
     */
    public boolean linkRestoreTask(
            long batchId,
            long operationTaskId,
            Instant updatedAt) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_archive_batch
                        SET operation_task_id = :operationTaskId,
                            updated_at = :updatedAt
                        WHERE id = :batchId
                          AND status IN ('SUCCEEDED', 'FAILED')
                          AND manifest_bucket IS NOT NULL
                          AND manifest_object_key IS NOT NULL
                          AND manifest_hash IS NOT NULL
                          AND verified_at IS NOT NULL
                          AND EXISTS (
                              SELECT 1
                              FROM sys_operation_task new_task
                              WHERE new_task.id = :operationTaskId
                                AND new_task.task_type = 'ARCHIVE_RESTORE'
                                AND new_task.resource_type = 'ARCHIVE_BATCH'
                                AND new_task.resource_id =
                                    CAST(:batchId AS VARCHAR)
                                AND new_task.status = 'PENDING'
                          )
                          AND NOT EXISTS (
                              SELECT 1
                              FROM sys_operation_task active_task
                              WHERE active_task.id = operation_task_id
                                AND active_task.id <> :operationTaskId
                                AND active_task.task_type =
                                    'ARCHIVE_RESTORE'
                                AND active_task.status IN (
                                    'PENDING', 'RUNNING'
                                )
                          )
                        """)
                .param("batchId", batchId)
                .param("operationTaskId", operationTaskId)
                .param(
                        "updatedAt",
                        updatedAt.atOffset(ZoneOffset.UTC))
                .update() == 1;
    }

    /**
     * 由当前导出任务将已批准批次转为导出中。
     *
     * @param batchId 批次主键
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param updatedAt 更新时间
     * @return 是否完成状态转换
     */
    public boolean beginExport(
            long batchId,
            long taskId,
            String workerId,
            Instant updatedAt) {
        OffsetDateTime updateTime =
                updatedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_archive_batch batch
                        SET status = 'EXPORTING',
                            error_summary = NULL,
                            updated_at = :updatedAt
                        WHERE batch.id = :batchId
                          AND batch.operation_task_id = :taskId
                          AND batch.status IN ('APPROVED', 'EXPORTING')
                          AND EXISTS (
                              SELECT 1
                              FROM sys_operation_task task
                              WHERE task.id = :taskId
                                AND task.status = 'RUNNING'
                                AND task.worker_id = :workerId
                                AND task.lease_until >= :updatedAt
                                AND task.cancel_requested_at IS NULL
                          )
                        """)
                .param("batchId", batchId)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("updatedAt", updateTime)
                .update() == 1;
    }

    /**
     * 重试导出前清空当前批次未进入清理阶段的旧清单项。
     *
     * @param batchId 批次主键
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param updatedAt 更新时间
     * @return 是否仍持有可重置批次
     */
    public boolean resetItemsForExport(
            long batchId,
            long taskId,
            String workerId,
            Instant updatedAt) {
        OffsetDateTime updateTime =
                updatedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        WITH eligible_batch AS MATERIALIZED (
                            SELECT batch.id
                            FROM sys_archive_batch batch
                            JOIN sys_operation_task task
                              ON task.id = batch.operation_task_id
                            WHERE batch.id = :batchId
                              AND batch.operation_task_id = :taskId
                              AND batch.status = 'EXPORTING'
                              AND task.status = 'RUNNING'
                              AND task.worker_id = :workerId
                              AND task.lease_until >= :updatedAt
                              AND task.cancel_requested_at IS NULL
                            FOR UPDATE OF batch, task
                        ),
                        deleted_item AS (
                            DELETE FROM sys_archive_item item
                            USING eligible_batch
                            WHERE item.batch_id = eligible_batch.id
                            RETURNING item.id
                        )
                        SELECT EXISTS (
                            SELECT 1
                            FROM eligible_batch
                        )
                        """)
                .param("batchId", batchId)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("updatedAt", updateTime)
                .query(Boolean.class)
                .single();
    }

    /**
     * 保存一条已经通过对象复读校验的归档项。
     *
     * @param batchId 批次主键
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @param restoreOrder 恢复顺序
     * @param archiveObjectKey 对象 Key
     * @param payloadHash 对象哈希
     * @param payloadSize 对象字节数
     * @param updatedAt 更新时间
     * @return 是否保存成功
     */
    public boolean saveItem(
            long batchId,
            long taskId,
            String workerId,
            String resourceType,
            String resourceId,
            int restoreOrder,
            String archiveObjectKey,
            String payloadHash,
            long payloadSize,
            Instant updatedAt) {
        OffsetDateTime updateTime =
                updatedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_item (
                            batch_id, resource_type, resource_id,
                            restore_order, archive_object_key,
                            payload_hash, payload_size,
                            created_at, updated_at
                        )
                        SELECT
                            :batchId, :resourceType, :resourceId,
                            :restoreOrder, :archiveObjectKey,
                            :payloadHash, :payloadSize,
                            :updatedAt, :updatedAt
                        WHERE EXISTS (
                            SELECT 1
                            FROM sys_archive_batch batch
                            JOIN sys_operation_task task
                              ON task.id = batch.operation_task_id
                            WHERE batch.id = :batchId
                              AND batch.operation_task_id = :taskId
                              AND batch.status = 'EXPORTING'
                              AND task.status = 'RUNNING'
                              AND task.worker_id = :workerId
                              AND task.lease_until >= :updatedAt
                              AND task.cancel_requested_at IS NULL
                        )
                        ON CONFLICT (
                            batch_id, resource_type, resource_id
                        )
                        DO UPDATE SET
                            restore_order = EXCLUDED.restore_order,
                            archive_object_key =
                                EXCLUDED.archive_object_key,
                            payload_hash = EXCLUDED.payload_hash,
                            payload_size = EXCLUDED.payload_size,
                            restore_status = 'NOT_REQUESTED',
                            restored_at = NULL,
                            restore_error_summary = NULL,
                            updated_at = EXCLUDED.updated_at
                        RETURNING id
                        """)
                .param("batchId", batchId)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("resourceType", resourceType)
                .param("resourceId", resourceId)
                .param("restoreOrder", restoreOrder)
                .param("archiveObjectKey", archiveObjectKey)
                .param("payloadHash", payloadHash)
                .param("payloadSize", payloadSize)
                .param("updatedAt", updateTime)
                .query(Long.class)
                .optional()
                .isPresent();
    }

    /**
     * 保存已复读校验的版本化清单并将批次转为已校验。
     *
     * @param batchId 批次主键
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param manifestBucket 清单 Bucket
     * @param manifestObjectKey 清单 Key
     * @param manifestHash 清单哈希
     * @param itemCount 实际条目数
     * @param totalBytes 实际归档字节数
     * @param verifiedAt 校验时间
     * @return 是否完成状态转换
     */
    public boolean verifyBatch(
            long batchId,
            long taskId,
            String workerId,
            String manifestBucket,
            String manifestObjectKey,
            String manifestHash,
            long itemCount,
            long totalBytes,
            Instant verifiedAt) {
        OffsetDateTime verifiedTime =
                verifiedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_archive_batch batch
                        SET status = 'VERIFIED',
                            item_count = :itemCount,
                            estimated_bytes = :totalBytes,
                            manifest_bucket = :manifestBucket,
                            manifest_object_key = :manifestObjectKey,
                            manifest_hash = :manifestHash,
                            verified_at = :verifiedAt,
                            error_summary = NULL,
                            updated_at = :verifiedAt
                        WHERE batch.id = :batchId
                          AND batch.operation_task_id = :taskId
                          AND batch.status = 'EXPORTING'
                          AND (
                              SELECT COUNT(*)
                              FROM sys_archive_item item
                              WHERE item.batch_id = batch.id
                          ) = :itemCount
                          AND EXISTS (
                              SELECT 1
                              FROM sys_operation_task task
                              WHERE task.id = :taskId
                                AND task.status = 'RUNNING'
                                AND task.worker_id = :workerId
                                AND task.lease_until >= :verifiedAt
                                AND task.cancel_requested_at IS NULL
                          )
                        """)
                .param("batchId", batchId)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("manifestBucket", manifestBucket)
                .param("manifestObjectKey", manifestObjectKey)
                .param("manifestHash", manifestHash)
                .param("itemCount", itemCount)
                .param("totalBytes", totalBytes)
                .param("verifiedAt", verifiedTime)
                .update() == 1;
    }

    /**
     * 在任务进入不可取消阶段后将批次转为清理中。
     *
     * @param batchId 批次主键
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param updatedAt 更新时间
     * @return 是否完成状态转换
     */
    public boolean beginPurge(
            long batchId,
            long taskId,
            String workerId,
            Instant updatedAt) {
        OffsetDateTime updateTime =
                updatedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_archive_batch batch
                        SET status = 'PURGING',
                            updated_at = :updatedAt
                        WHERE batch.id = :batchId
                          AND batch.operation_task_id = :taskId
                          AND batch.status IN ('VERIFIED', 'PURGING')
                          AND EXISTS (
                              SELECT 1
                              FROM sys_operation_task task
                              WHERE task.id = :taskId
                                AND task.status = 'RUNNING'
                                AND task.stage = 'ARCHIVE_PURGE'
                                AND task.worker_id = :workerId
                                AND task.lease_until >= :updatedAt
                                AND task.cancel_requested_at IS NULL
                          )
                        """)
                .param("batchId", batchId)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("updatedAt", updateTime)
                .update() == 1;
    }

    /**
     * 由当前租约 Worker 完成清理批次。
     *
     * @param batchId 批次主键
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param completedAt 完成时间
     * @return 是否完成状态转换
     */
    public boolean completeBatch(
            long batchId,
            long taskId,
            String workerId,
            Instant completedAt) {
        OffsetDateTime completedTime =
                completedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_archive_batch batch
                        SET status = 'SUCCEEDED',
                            completed_at = COALESCE(
                                completed_at,
                                :completedAt
                            ),
                            error_summary = NULL,
                            updated_at = :completedAt
                        WHERE batch.id = :batchId
                          AND batch.operation_task_id = :taskId
                          AND batch.status = 'PURGING'
                          AND EXISTS (
                              SELECT 1
                              FROM sys_operation_task task
                              WHERE task.id = :taskId
                                AND task.status = 'RUNNING'
                                AND task.stage = 'ARCHIVE_PURGE'
                                AND task.worker_id = :workerId
                                AND task.lease_until >= :completedAt
                                AND task.cancel_requested_at IS NULL
                          )
                        """)
                .param("batchId", batchId)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("completedAt", completedTime)
                .update() == 1;
    }

    /**
     * 由当前租约 Worker 保存归档批次失败摘要。
     *
     * @param batchId 批次主键
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param errorSummary 稳定错误摘要
     * @param failedAt 失败时间
     * @return 是否写入失败状态
     */
    public boolean failBatch(
            long batchId,
            long taskId,
            String workerId,
            String errorSummary,
            Instant failedAt) {
        OffsetDateTime failedTime =
                failedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_archive_batch batch
                        SET status = 'FAILED',
                            error_summary = :errorSummary,
                            completed_at = COALESCE(
                                completed_at,
                                :failedAt
                            ),
                            updated_at = :failedAt
                        WHERE batch.id = :batchId
                          AND batch.operation_task_id = :taskId
                          AND batch.status <> 'SUCCEEDED'
                          AND EXISTS (
                              SELECT 1
                              FROM sys_operation_task task
                              WHERE task.id = :taskId
                                AND task.status = 'RUNNING'
                                AND task.worker_id = :workerId
                                AND task.lease_until >= :failedAt
                                AND task.cancel_requested_at IS NULL
                          )
                        """)
                .param("batchId", batchId)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("errorSummary", errorSummary)
                .param("failedAt", failedTime)
                .update() == 1;
    }

    /**
     * 查找最近一次已校验归档中的指定资源。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @return 最近归档项
     */
    public Optional<ArchiveItemRecord> findLatestVerifiedItem(
            String resourceType,
            String resourceId) {
        return jdbcClient.sql(itemSelect("""
                        WHERE item.resource_type = :resourceType
                          AND item.resource_id = :resourceId
                          AND batch.verified_at IS NOT NULL
                          AND batch.manifest_bucket IS NOT NULL
                          AND batch.manifest_object_key IS NOT NULL
                          AND batch.manifest_hash IS NOT NULL
                          AND batch.status IN ('SUCCEEDED', 'FAILED')
                        ORDER BY batch.verified_at DESC, item.id DESC
                        LIMIT 1
                        """))
                .param("resourceType", resourceType)
                .param("resourceId", resourceId)
                .query(this::mapItem)
                .optional();
    }

    /**
     * 将归档项标记为恢复中。
     *
     * @param itemId 归档项主键
     * @param taskId 恢复任务主键
     * @param workerId Worker 标识
     * @param updatedAt 更新时间
     * @return 是否更新成功
     */
    public boolean markItemRestoring(
            long itemId,
            long taskId,
            String workerId,
            Instant updatedAt) {
        return updateRestoreState(
                itemId,
                taskId,
                workerId,
                "RUNNING",
                null,
                updatedAt);
    }

    /**
     * 将归档项标记为恢复成功。
     *
     * @param itemId 归档项主键
     * @param taskId 恢复任务主键
     * @param workerId Worker 标识
     * @param restoredAt 恢复时间
     * @return 是否更新成功
     */
    public boolean markItemRestored(
            long itemId,
            long taskId,
            String workerId,
            Instant restoredAt) {
        return updateRestoreState(
                itemId,
                taskId,
                workerId,
                "SUCCEEDED",
                null,
                restoredAt);
    }

    /**
     * 将归档项标记为恢复失败。
     *
     * @param itemId 归档项主键
     * @param taskId 恢复任务主键
     * @param workerId Worker 标识
     * @param errorSummary 稳定错误摘要
     * @param failedAt 失败时间
     * @return 是否更新成功
     */
    public boolean markItemRestoreFailed(
            long itemId,
            long taskId,
            String workerId,
            String errorSummary,
            Instant failedAt) {
        return updateRestoreState(
                itemId,
                taskId,
                workerId,
                "FAILED",
                errorSummary,
                failedAt);
    }

    /**
     * 在当前恢复任务租约内更新归档项恢复状态。
     *
     * @param itemId 归档项主键
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param restoreStatus 恢复状态
     * @param errorSummary 可选错误摘要
     * @param updatedAt 更新时间
     * @return 是否更新成功
     */
    private boolean updateRestoreState(
            long itemId,
            long taskId,
            String workerId,
            String restoreStatus,
            String errorSummary,
            Instant updatedAt) {
        OffsetDateTime updateTime =
                updatedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_archive_item item
                        SET restore_status = :restoreStatus,
                            restored_at = CASE
                                WHEN :restoreStatus = 'SUCCEEDED'
                                    THEN :updatedAt
                                ELSE NULL
                            END,
                            restore_error_summary = :errorSummary,
                            updated_at = :updatedAt
                        WHERE item.id = :itemId
                          AND EXISTS (
                              SELECT 1
                              FROM sys_operation_task task
                              JOIN sys_archive_batch root_batch
                                ON root_batch.operation_task_id = task.id
                              JOIN sys_archive_batch item_batch
                                ON item_batch.id = item.batch_id
                              WHERE task.id = :taskId
                                AND task.task_type = 'ARCHIVE_RESTORE'
                                AND task.resource_type = 'ARCHIVE_BATCH'
                                AND task.resource_id =
                                    CAST(root_batch.id AS VARCHAR)
                                AND task.status = 'RUNNING'
                                AND task.stage = 'RESTORING'
                                AND task.worker_id = :workerId
                                AND task.lease_until >= :updatedAt
                                AND task.cancel_requested_at IS NULL
                                AND root_batch.status IN (
                                    'SUCCEEDED', 'FAILED'
                                )
                                AND root_batch.verified_at IS NOT NULL
                                AND root_batch.manifest_bucket IS NOT NULL
                                AND root_batch.manifest_object_key IS NOT NULL
                                AND root_batch.manifest_hash IS NOT NULL
                                AND item_batch.status IN (
                                    'SUCCEEDED', 'FAILED'
                                )
                                AND item_batch.verified_at IS NOT NULL
                                AND item_batch.manifest_bucket IS NOT NULL
                                AND item_batch.manifest_object_key IS NOT NULL
                                AND item_batch.manifest_hash IS NOT NULL
                          )
                        """)
                .param("itemId", itemId)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("restoreStatus", restoreStatus)
                .param(
                        "errorSummary",
                        errorSummary,
                        java.sql.Types.VARCHAR)
                .param("updatedAt", updateTime)
                .update() == 1;
    }

    /**
     * 生成批次与策略联查 SQL。
     *
     * @param suffix 查询条件
     * @return 完整 SQL
     */
    private String batchSelect(String suffix) {
        return """
                SELECT batch.id, batch.policy_id, batch.status,
                       batch.range_start, batch.range_end,
                       batch.item_count, batch.estimated_bytes,
                       batch.manifest_bucket, batch.manifest_object_key,
                       batch.manifest_hash, batch.operation_task_id,
                       batch.created_by_user_id,
                       batch.approved_by_user_id, batch.approved_at,
                       batch.verified_at, batch.completed_at,
                       batch.error_summary,
                       batch.created_at, batch.updated_at,
                       policy.resource_type AS policy_resource_type,
                       policy.retention_days,
                       policy.selection_config::TEXT,
                       policy.archive_bucket, policy.archive_prefix
                FROM sys_archive_batch batch
                JOIN sys_archive_policy policy
                  ON policy.id = batch.policy_id
                """ + suffix;
    }

    /**
     * 生成归档项、批次和策略联查 SQL。
     *
     * @param suffix 查询条件
     * @return 完整 SQL
     */
    private String itemSelect(String suffix) {
        return """
                SELECT item.id, item.batch_id, item.resource_type,
                       item.resource_id, item.restore_order,
                       item.archive_object_key, item.payload_hash,
                       item.payload_size, item.restore_status,
                       item.restored_at, item.restore_error_summary,
                       item.created_at, item.updated_at,
                       policy.archive_bucket
                FROM sys_archive_item item
                JOIN sys_archive_batch batch
                  ON batch.id = item.batch_id
                JOIN sys_archive_policy policy
                  ON policy.id = batch.policy_id
                """ + suffix;
    }

    /**
     * 映射归档策略查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 归档策略
     * @throws SQLException 字段读取失败
     */
    private ArchivePolicyRecord mapPolicy(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new ArchivePolicyRecord(
                resultSet.getLong("id"),
                resultSet.getString("name"),
                resultSet.getString("resource_type"),
                resultSet.getInt("retention_days"),
                resultSet.getString("execution_mode"),
                resultSet.getString("schedule_cron"),
                resultSet.getString("selection_config"),
                resultSet.getString("storage_type"),
                resultSet.getString("archive_bucket"),
                resultSet.getString("archive_prefix"),
                resultSet.getBoolean("enabled"),
                resultSet.getLong("created_by_user_id"),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 映射归档批次查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 归档批次
     * @throws SQLException 字段读取失败
     */
    private ArchiveBatchRecord mapBatch(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new ArchiveBatchRecord(
                resultSet.getLong("id"),
                resultSet.getLong("policy_id"),
                resultSet.getString("status"),
                resultSet.getObject("range_start", OffsetDateTime.class),
                resultSet.getObject("range_end", OffsetDateTime.class),
                resultSet.getLong("item_count"),
                resultSet.getObject("estimated_bytes", Long.class),
                resultSet.getString("manifest_bucket"),
                resultSet.getString("manifest_object_key"),
                resultSet.getString("manifest_hash"),
                resultSet.getObject("operation_task_id", Long.class),
                resultSet.getLong("created_by_user_id"),
                resultSet.getObject("approved_by_user_id", Long.class),
                resultSet.getObject("approved_at", OffsetDateTime.class),
                resultSet.getObject("verified_at", OffsetDateTime.class),
                resultSet.getObject("completed_at", OffsetDateTime.class),
                resultSet.getString("error_summary"),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class),
                resultSet.getString("policy_resource_type"),
                resultSet.getInt("retention_days"),
                resultSet.getString("selection_config"),
                resultSet.getString("archive_bucket"),
                resultSet.getString("archive_prefix"));
    }

    /**
     * 映射归档项查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 归档项
     * @throws SQLException 字段读取失败
     */
    private ArchiveItemRecord mapItem(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new ArchiveItemRecord(
                resultSet.getLong("id"),
                resultSet.getLong("batch_id"),
                resultSet.getString("resource_type"),
                resultSet.getString("resource_id"),
                resultSet.getInt("restore_order"),
                resultSet.getString("archive_object_key"),
                resultSet.getString("payload_hash"),
                resultSet.getLong("payload_size"),
                resultSet.getString("restore_status"),
                resultSet.getObject("restored_at", OffsetDateTime.class),
                resultSet.getString("restore_error_summary"),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class),
                resultSet.getString("archive_bucket"));
    }

    /**
     * 将可选时间转换为数据库时间。
     *
     * @param instant 可选时间
     * @return UTC 偏移时间
     */
    private OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    public record ArchivePolicyRecord(
            long id,
            String name,
            String resourceType,
            int retentionDays,
            String executionMode,
            String scheduleCron,
            String selectionConfigJson,
            String storageType,
            String archiveBucket,
            String archivePrefix,
            boolean enabled,
            long createdByUserId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record ArchiveBatchRecord(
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
            OffsetDateTime updatedAt,
            String resourceType,
            int retentionDays,
            String selectionConfigJson,
            String archiveBucket,
            String archivePrefix) {
    }

    public record ArchiveItemRecord(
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
            OffsetDateTime updatedAt,
            String archiveBucket) {
    }

    public record ArchivePage<T>(
            List<T> items,
            long total) {
    }
}
