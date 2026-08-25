package com.haozgpt.module.system.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * System 模块自有运维任务仓储。
 */
@Repository
public class OperationTaskRepository {

    private static final int MAX_ATTEMPTS = 3;

    private final JdbcClient jdbcClient;

    /**
     * 创建运维任务仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public OperationTaskRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 按类型和时间查询运维任务前缀及全部状态计数。
     *
     * @param type 可选任务类型
     * @param from 可选开始时间
     * @param to 可选结束时间
     * @param status 可选任务状态
     * @param limit 最大详情数量
     * @return 任务查询结果
     */
    public OperationTaskPage findTasks(
            String type,
            OffsetDateTime from,
            OffsetDateTime to,
            String status,
            int limit) {
        List<OperationTaskRecord> items = jdbcClient.sql(
                        """
                        SELECT id, task_type, resource_type, resource_id,
                               status, stage, progress_current, progress_total,
                               attempt_count, available_at, claimed_at,
                               lease_until, worker_id, cancel_requested_at,
                               cancelled_by_user_id, cancel_reason,
                               error_summary, started_at, completed_at,
                               created_at, updated_at
                        FROM sys_operation_task
                        WHERE (
                            CAST(:type AS VARCHAR) IS NULL
                            OR task_type = :type
                        )
                          AND (
                            CAST(:from AS TIMESTAMPTZ) IS NULL
                            OR created_at >= :from
                          )
                          AND (
                            CAST(:to AS TIMESTAMPTZ) IS NULL
                            OR created_at < :to
                          )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                          )
                        ORDER BY created_at DESC, id DESC
                        LIMIT :limit
                        """)
                .param("type", type, java.sql.Types.VARCHAR)
                .param("from", from, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("to", to, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("status", status, java.sql.Types.VARCHAR)
                .param("limit", limit)
                .query(this::mapTask)
                .list();
        OperationTaskCounts counts = jdbcClient.sql(
                        """
                        SELECT COUNT(*) AS total,
                               COUNT(*) FILTER (
                                   WHERE status = 'PENDING'
                               ) AS queued,
                               COUNT(*) FILTER (
                                   WHERE status = 'RUNNING'
                               ) AS running,
                               COUNT(*) FILTER (
                                   WHERE status = 'FAILED'
                               ) AS failed,
                               COUNT(*) FILTER (
                                   WHERE status = 'CANCELLED'
                               ) AS cancelled,
                               COUNT(*) FILTER (
                                   WHERE status = 'SUCCEEDED'
                               ) AS completed
                        FROM sys_operation_task
                        WHERE (
                            CAST(:type AS VARCHAR) IS NULL
                            OR task_type = :type
                        )
                          AND (
                            CAST(:from AS TIMESTAMPTZ) IS NULL
                            OR created_at >= :from
                          )
                          AND (
                            CAST(:to AS TIMESTAMPTZ) IS NULL
                            OR created_at < :to
                          )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                          )
                        """)
                .param("type", type, java.sql.Types.VARCHAR)
                .param("from", from, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("to", to, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("status", status, java.sql.Types.VARCHAR)
                .query((resultSet, rowNumber) -> new OperationTaskCounts(
                        resultSet.getLong("total"),
                        resultSet.getLong("queued"),
                        resultSet.getLong("running"),
                        resultSet.getLong("failed"),
                        resultSet.getLong("cancelled"),
                        resultSet.getLong("completed")))
                .single();
        return new OperationTaskPage(items, counts);
    }

    /**
     * 按类型和主键查询一条运维任务。
     *
     * @param type 任务类型
     * @param id 任务主键
     * @return 运维任务
     */
    public Optional<OperationTaskRecord> findByTypeAndId(
            String type,
            long id) {
        return jdbcClient.sql(
                        """
                        SELECT id, task_type, resource_type, resource_id,
                               status, stage, progress_current, progress_total,
                               attempt_count, available_at, claimed_at,
                               lease_until, worker_id, cancel_requested_at,
                               cancelled_by_user_id, cancel_reason,
                               error_summary, started_at, completed_at,
                               created_at, updated_at
                        FROM sys_operation_task
                        WHERE id = :id
                          AND task_type = :type
                        """)
                .param("id", id)
                .param("type", type)
                .query(this::mapTask)
                .optional();
    }

    /**
     * 创建一条可由现有租约机制领取的 System 运维任务。
     *
     * @param taskType 任务类型
     * @param resourceType 关联资源类型
     * @param resourceId 关联资源标识
     * @param requestJson 非敏感请求 JSON
     * @param availableAt 最早可领取时间
     * @param administratorId 发起管理员主键
     * @return 运维任务主键
     */
    public long create(
            String taskType,
            String resourceType,
            String resourceId,
            String requestJson,
            Instant availableAt,
            long administratorId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_operation_task (
                            task_type, resource_type, resource_id,
                            request_json, available_at, created_by_user_id
                        )
                        VALUES (
                            :taskType, :resourceType, :resourceId,
                            CAST(:requestJson AS JSONB), :availableAt,
                            :administratorId
                        )
                        RETURNING id
                        """)
                .param("taskType", taskType)
                .param("resourceType", resourceType)
                .param("resourceId", resourceId)
                .param("requestJson", requestJson)
                .param(
                        "availableAt",
                        availableAt.atOffset(ZoneOffset.UTC))
                .param("administratorId", administratorId)
                .query(Long.class)
                .single();
    }

    /**
     * 将新建任务关联到创建后才取得主键的治理资源。
     *
     * @param taskId 任务主键
     * @param resourceType 资源类型
     * @param resourceId 资源标识
     * @return 是否完成关联
     */
    public boolean linkResource(
            long taskId,
            String resourceType,
            String resourceId) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET resource_type = :resourceType,
                            resource_id = :resourceId,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :taskId
                          AND status = 'PENDING'
                        """)
                .param("taskId", taskId)
                .param("resourceType", resourceType)
                .param("resourceId", resourceId)
                .update() == 1;
    }

    /**
     * 读取运维任务的非敏感请求 JSON。
     *
     * @param taskId 任务主键
     * @return 请求 JSON
     */
    public String requestJson(long taskId) {
        return jdbcClient.sql(
                        """
                        SELECT request_json::TEXT
                        FROM sys_operation_task
                        WHERE id = :taskId
                        """)
                .param("taskId", taskId)
                .query(String.class)
                .single();
    }

    /**
     * 由当前租约 Worker 原子更新阶段和进度。
     *
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param stage 当前阶段
     * @param progressCurrent 当前进度
     * @param progressTotal 总进度
     * @param updatedAt 更新时间
     * @return 是否更新成功
     */
    public boolean updateProgress(
            long taskId,
            String workerId,
            String stage,
            long progressCurrent,
            Long progressTotal,
            Instant updatedAt) {
        OffsetDateTime updateTime =
                updatedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET stage = :stage,
                            progress_current = :progressCurrent,
                            progress_total = :progressTotal,
                            heartbeat_at = :updatedAt,
                            updated_at = :updatedAt
                        WHERE id = :taskId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND lease_until >= :updatedAt
                          AND cancel_requested_at IS NULL
                        """)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("stage", stage)
                .param("progressCurrent", progressCurrent)
                .param("progressTotal", progressTotal)
                .param("updatedAt", updateTime)
                .update() == 1;
    }

    /**
     * 判断运行中任务的当前租约是否仍属于指定 Worker。
     *
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param now 当前动作时间
     * @return 是否仍持有运行租约
     */
    public boolean isOwnedAndRunning(
            long taskId,
            String workerId,
            Instant now) {
        return jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM sys_operation_task
                        WHERE id = :taskId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND lease_until >= :now
                          AND cancel_requested_at IS NULL
                        """)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query(Long.class)
                .single() == 1L;
    }

    /**
     * 由当前未过期租约 Worker 原子续租并刷新心跳。
     *
     * @param taskId 任务主键
     * @param workerId Worker 标识
     * @param now 当前时间
     * @param leaseDuration 新租约时长
     * @return 是否成功续租
     */
    public boolean renewLease(
            long taskId,
            String workerId,
            Instant now,
            Duration leaseDuration) {
        OffsetDateTime heartbeatAt = now.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET heartbeat_at = :now,
                            lease_until = :leaseUntil,
                            updated_at = :now
                        WHERE id = :taskId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND lease_until >= :now
                          AND cancel_requested_at IS NULL
                        """)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("now", heartbeatAt)
                .param(
                        "leaseUntil",
                        heartbeatAt.plus(leaseDuration))
                .update() == 1;
    }

    /**
     * 由当前租约 Worker 将任务原子收敛为成功。
     *
     * @param taskId 任务主键
     * @param workerId 当前 Worker 标识
     * @param stage 完成阶段
     * @param progressCurrent 当前进度
     * @param progressTotal 总进度
     * @param resultSummaryJson 脱敏结果 JSON
     * @param completedAt 完成时间
     * @return 是否成功写入终态
     */
    public boolean succeed(
            long taskId,
            String workerId,
            String stage,
            long progressCurrent,
            Long progressTotal,
            String resultSummaryJson,
            Instant completedAt) {
        OffsetDateTime completedTime =
                completedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET status = 'SUCCEEDED',
                            stage = :stage,
                            progress_current = :progressCurrent,
                            progress_total = :progressTotal,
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
                        WHERE id = :taskId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND lease_until >= :completedAt
                          AND cancel_requested_at IS NULL
                        """)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("stage", stage)
                .param("progressCurrent", progressCurrent)
                .param("progressTotal", progressTotal)
                .param("resultSummaryJson", resultSummaryJson)
                .param("completedAt", completedTime)
                .update() == 1;
    }

    /**
     * 由当前租约 Worker 将任务原子收敛为失败并保存稳定错误摘要。
     *
     * @param taskId 任务主键
     * @param workerId 当前 Worker 标识
     * @param stage 失败阶段
     * @param errorSummary 稳定脱敏错误摘要
     * @param failedAt 失败时间
     * @return 是否成功写入终态
     */
    public boolean fail(
            long taskId,
            String workerId,
            String stage,
            String errorSummary,
            Instant failedAt) {
        OffsetDateTime failedTime = failedAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET status = 'FAILED',
                            stage = :stage,
                            claimed_at = NULL,
                            lease_until = NULL,
                            heartbeat_at = NULL,
                            worker_id = NULL,
                            error_summary = :errorSummary,
                            completed_at = :failedAt,
                            updated_at = :failedAt
                        WHERE id = :taskId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND lease_until >= :failedAt
                          AND cancel_requested_at IS NULL
                        """)
                .param("taskId", taskId)
                .param("workerId", workerId)
                .param("stage", stage)
                .param("errorSummary", errorSummary)
                .param("failedAt", failedTime)
                .update() == 1;
    }

    /**
     * 将排队或运行中的运维任务原子转为取消终态。
     *
     * @param type 任务类型
     * @param id 任务主键
     * @param administratorId 管理员主键
     * @param reason 取消原因
     * @return 是否完成状态转换
     */
    public boolean cancel(
            String type,
            long id,
            long administratorId,
            String reason) {
        return jdbcClient.sql(
                        """
                        WITH cancelled_task AS (
                            UPDATE sys_operation_task task
                            SET status = 'CANCELLED',
                                cancel_requested_at = COALESCE(
                                    cancel_requested_at,
                                    CURRENT_TIMESTAMP
                                ),
                                cancelled_by_user_id = COALESCE(
                                    cancelled_by_user_id,
                                    :administratorId
                                ),
                                cancel_reason = COALESCE(
                                    cancel_reason,
                                    :reason
                                ),
                                claimed_at = NULL,
                                lease_until = NULL,
                                heartbeat_at = NULL,
                                worker_id = NULL,
                                completed_at = COALESCE(
                                    completed_at,
                                    CURRENT_TIMESTAMP
                                ),
                                updated_at = CURRENT_TIMESTAMP
                            WHERE id = :id
                              AND task_type = :type
                              AND status IN ('PENDING', 'RUNNING')
                              AND NOT (
                                  task_type = 'ARCHIVE_EXPORT'
                                  AND EXISTS (
                                      SELECT 1
                                      FROM sys_archive_batch batch
                                      WHERE batch.operation_task_id = task.id
                                        AND batch.status = 'PURGING'
                                  )
                              )
                              AND NOT (
                                  (
                                      task_type = 'STORAGE_CLEANUP'
                                      AND COALESCE(stage, '') = 'DELETING'
                                  )
                                  OR (
                                      task_type IN (
                                          'ARCHIVE_EXPORT',
                                          'ARCHIVE_PURGE'
                                      )
                                      AND COALESCE(stage, '') IN (
                                          'ARCHIVE_PURGE',
                                          'PURGING'
                                      )
                                  )
                                  OR (
                                      task_type = 'ARCHIVE_RESTORE'
                                      AND COALESCE(stage, '') = 'RESTORING'
                                  )
                            )
                            RETURNING id, task_type
                        ),
                        reset_archive_batch AS (
                            UPDATE sys_archive_batch batch
                            SET status = 'PREVIEWED',
                                operation_task_id = NULL,
                                manifest_bucket = CASE
                                    WHEN batch.status = 'VERIFIED'
                                        THEN batch.manifest_bucket
                                    ELSE NULL
                                END,
                                manifest_object_key = CASE
                                    WHEN batch.status = 'VERIFIED'
                                        THEN batch.manifest_object_key
                                    ELSE NULL
                                END,
                                manifest_hash = CASE
                                    WHEN batch.status = 'VERIFIED'
                                        THEN batch.manifest_hash
                                    ELSE NULL
                                END,
                                approved_by_user_id = NULL,
                                approved_at = NULL,
                                verified_at = CASE
                                    WHEN batch.status = 'VERIFIED'
                                        THEN batch.verified_at
                                    ELSE NULL
                                END,
                                error_summary = NULL,
                                completed_at = NULL,
                                updated_at = CURRENT_TIMESTAMP
                            WHERE batch.operation_task_id IN (
                                SELECT id
                                FROM cancelled_task
                                WHERE task_type = 'ARCHIVE_EXPORT'
                            )
                              AND batch.status IN (
                                  'APPROVED', 'EXPORTING', 'VERIFIED'
                              )
                            RETURNING batch.id
                        ),
                        failed_cleanup AS (
                            UPDATE sys_storage_cleanup_request cleanup
                            SET status = 'FAILED',
                                error_summary =
                                    'storage-cleanup-cancelled',
                                executed_at = NULL,
                                updated_at = CURRENT_TIMESTAMP
                            WHERE cleanup.operation_task_id IN (
                                SELECT id
                                FROM cancelled_task
                                WHERE task_type = 'STORAGE_CLEANUP'
                            )
                              AND cleanup.status IN (
                                  'PENDING', 'APPROVED',
                                  'WAITING_RETENTION', 'RUNNING'
                            )
                            RETURNING cleanup.storage_issue_id
                        ),
                        reopened_issue AS (
                            UPDATE sys_storage_issue issue
                            SET status = 'OPEN',
                                resolution_note = NULL,
                                resolved_by_user_id = NULL,
                                resolved_at = NULL,
                                updated_at = CURRENT_TIMESTAMP
                            WHERE issue.id IN (
                                SELECT storage_issue_id
                                FROM failed_cleanup
                            )
                              AND issue.status = 'CLEANUP_REQUESTED'
                            RETURNING issue.id
                        )
                        SELECT COUNT(*)
                        FROM cancelled_task
                        """)
                .param("id", id)
                .param("type", type)
                .param("administratorId", administratorId)
                .param("reason", reason)
                .query(Long.class)
                .single() == 1L;
    }

    /**
     * 领取指定类型的一条任务，并恢复未耗尽的过期租约。
     *
     * @param type 任务类型
     * @param workerId 工作线程标识
     * @param now 当前时间
     * @param leaseDuration 租约时长
     * @return 已领取任务
     */
    @Transactional
    public Optional<OperationTaskRecord> claimNext(
            String type,
            String workerId,
            Instant now,
            Duration leaseDuration) {
        OffsetDateTime claimedAt = now.atOffset(ZoneOffset.UTC);
        settleExpiredCancellation(type, claimedAt);
        expireExhausted(type, claimedAt);
        return jdbcClient.sql(
                        """
                        WITH candidate AS (
                            SELECT id
                            FROM sys_operation_task
                            WHERE task_type = :type
                              AND cancel_requested_at IS NULL
                              AND attempt_count < :maxAttempts
                              AND available_at <= :now
                              AND (
                                  status = 'PENDING'
                                  OR (
                                      status = 'RUNNING'
                                      AND lease_until < :now
                                  )
                              )
                            ORDER BY available_at, id
                            FOR UPDATE SKIP LOCKED
                            LIMIT 1
                        )
                        UPDATE sys_operation_task task
                        SET status = 'RUNNING',
                            attempt_count = task.attempt_count + 1,
                            claimed_at = :now,
                            lease_until = :leaseUntil,
                            heartbeat_at = :now,
                            worker_id = :workerId,
                            started_at = COALESCE(started_at, :now),
                            error_summary = NULL,
                            updated_at = :now
                        FROM candidate
                        WHERE task.id = candidate.id
                        RETURNING task.*
                        """)
                .param("type", type)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", claimedAt)
                .param("leaseUntil", claimedAt.plus(leaseDuration))
                .param("workerId", workerId)
                .query(this::mapTask)
                .optional();
    }

    /**
     * 让已请求取消的排队或过期租约任务优先进入取消终态。
     *
     * @param type 任务类型
     * @param now 当前时间
     */
    private void settleExpiredCancellation(
            String type,
            OffsetDateTime now) {
        jdbcClient.sql(
                        """
                        WITH cancelled_task AS (
                            UPDATE sys_operation_task
                            SET status = 'CANCELLED',
                                claimed_at = NULL,
                                lease_until = NULL,
                                heartbeat_at = NULL,
                                worker_id = NULL,
                                completed_at = COALESCE(
                                    completed_at,
                                    :now
                                ),
                                updated_at = :now
                            WHERE task_type = :type
                              AND cancel_requested_at IS NOT NULL
                              AND (
                                  status = 'PENDING'
                                  OR (
                                      status = 'RUNNING'
                                      AND lease_until < :now
                                  )
                              )
                            RETURNING id, task_type
                        ),
                        failed_cleanup AS (
                            UPDATE sys_storage_cleanup_request cleanup
                            SET status = 'FAILED',
                                error_summary =
                                    'storage-cleanup-cancelled',
                                executed_at = NULL,
                                updated_at = :now
                            WHERE cleanup.operation_task_id IN (
                                SELECT id
                                FROM cancelled_task
                                WHERE task_type = 'STORAGE_CLEANUP'
                            )
                              AND cleanup.status IN (
                                  'PENDING', 'APPROVED',
                                  'WAITING_RETENTION', 'RUNNING'
                            )
                            RETURNING cleanup.storage_issue_id
                        ),
                        reopened_issue AS (
                            UPDATE sys_storage_issue issue
                            SET status = 'OPEN',
                                resolution_note = NULL,
                                resolved_by_user_id = NULL,
                                resolved_at = NULL,
                                updated_at = :now
                            WHERE issue.id IN (
                                SELECT storage_issue_id
                                FROM failed_cleanup
                            )
                              AND issue.status = 'CLEANUP_REQUESTED'
                            RETURNING issue.id
                        )
                        SELECT COUNT(*)
                        FROM cancelled_task
                        """)
                .param("type", type)
                .param("now", now)
                .query(Long.class)
                .single();
    }

    /**
     * 将耗尽重试次数的过期运维任务转为失败终态。
     *
     * @param type 任务类型
     * @param now 当前时间
     */
    private void expireExhausted(String type, OffsetDateTime now) {
        jdbcClient.sql(
                        """
                        WITH failed_task AS (
                            UPDATE sys_operation_task
                            SET status = 'FAILED',
                                claimed_at = NULL,
                                lease_until = NULL,
                                heartbeat_at = NULL,
                                worker_id = NULL,
                                error_summary =
                                    '任务执行超过最大尝试次数',
                                completed_at = COALESCE(
                                    completed_at,
                                    :now
                                ),
                                updated_at = :now
                            WHERE task_type = :type
                              AND status = 'RUNNING'
                              AND cancel_requested_at IS NULL
                              AND attempt_count >= :maxAttempts
                              AND lease_until < :now
                            RETURNING id, task_type
                        ),
                        failed_cleanup AS (
                            UPDATE sys_storage_cleanup_request cleanup
                            SET status = 'FAILED',
                                error_summary =
                                    'storage-cleanup-attempts-exhausted',
                                executed_at = NULL,
                                updated_at = :now
                            WHERE cleanup.operation_task_id IN (
                                SELECT id
                                FROM failed_task
                                WHERE task_type = 'STORAGE_CLEANUP'
                            )
                              AND cleanup.status IN (
                                  'PENDING', 'APPROVED',
                                  'WAITING_RETENTION', 'RUNNING'
                            )
                            RETURNING cleanup.storage_issue_id
                        ),
                        failed_archive_batch AS (
                            UPDATE sys_archive_batch batch
                            SET status = 'FAILED',
                                error_summary =
                                    'archive-export-attempts-exhausted',
                                completed_at = COALESCE(
                                    completed_at,
                                    :now
                                ),
                                updated_at = :now
                            WHERE batch.operation_task_id IN (
                                SELECT id
                                FROM failed_task
                                WHERE task_type = 'ARCHIVE_EXPORT'
                            )
                              AND batch.status IN (
                                  'APPROVED', 'EXPORTING',
                                  'VERIFIED', 'PURGING'
                              )
                            RETURNING batch.id
                        ),
                        reopened_issue AS (
                            UPDATE sys_storage_issue issue
                            SET status = 'OPEN',
                                resolution_note = NULL,
                                resolved_by_user_id = NULL,
                                resolved_at = NULL,
                                updated_at = :now
                            WHERE issue.id IN (
                                SELECT storage_issue_id
                                FROM failed_cleanup
                            )
                              AND issue.status = 'CLEANUP_REQUESTED'
                            RETURNING issue.id
                        )
                        SELECT COUNT(*)
                        FROM failed_task
                        """)
                .param("type", type)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", now)
                .query(Long.class)
                .single();
    }

    /**
     * 将查询行映射为运维任务。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 运维任务
     * @throws SQLException 字段读取失败
     */
    private OperationTaskRecord mapTask(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new OperationTaskRecord(
                resultSet.getLong("id"),
                resultSet.getString("task_type"),
                resultSet.getString("resource_type"),
                resultSet.getString("resource_id"),
                resultSet.getString("status"),
                resultSet.getString("stage"),
                resultSet.getLong("progress_current"),
                resultSet.getObject("progress_total", Long.class),
                resultSet.getInt("attempt_count"),
                resultSet.getObject("available_at", OffsetDateTime.class),
                resultSet.getObject("claimed_at", OffsetDateTime.class),
                resultSet.getObject("lease_until", OffsetDateTime.class),
                resultSet.getString("worker_id"),
                resultSet.getObject(
                        "cancel_requested_at",
                        OffsetDateTime.class),
                resultSet.getObject(
                        "cancelled_by_user_id",
                        Long.class),
                resultSet.getString("cancel_reason"),
                resultSet.getString("error_summary"),
                resultSet.getObject("started_at", OffsetDateTime.class),
                resultSet.getObject("completed_at", OffsetDateTime.class),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    public record OperationTaskRecord(
            long id,
            String taskType,
            String resourceType,
            String resourceId,
            String status,
            String stage,
            long progressCurrent,
            Long progressTotal,
            int attemptCount,
            OffsetDateTime availableAt,
            OffsetDateTime claimedAt,
            OffsetDateTime leaseUntil,
            String workerId,
            OffsetDateTime cancelRequestedAt,
            Long cancelledByUserId,
            String cancelReason,
            String errorSummary,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record OperationTaskCounts(
            long total,
            long queued,
            long running,
            long failed,
            long cancelled,
            long completed) {
    }

    public record OperationTaskPage(
            List<OperationTaskRecord> items,
            OperationTaskCounts counts) {
    }
}
