package com.haozgpt.module.knowledge.repository;

import com.haozgpt.module.system.api.OperationsTaskContributor.CancelDecision;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelResult;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTask;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskContribution;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 知识导入预览和确认任务租约仓储。
 */
@Repository
public class KnowledgeImportJobRepository {

    private static final int MAX_ATTEMPTS = 3;

    private final JdbcClient jdbcClient;

    /**
     * 创建知识导入任务仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public KnowledgeImportJobRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 领取一条待处理或租约过期的导入任务。
     *
     * @param workerId 工作线程标识
     * @param now 当前时间
     * @param leaseDuration 租约时长
     * @return 已领取任务
     */
    @Transactional
    public Optional<ImportJob> claimNext(
            String workerId,
            Instant now,
            Duration leaseDuration) {
        OffsetDateTime claimedAt = now.atOffset(ZoneOffset.UTC);
        settleCancellationRequests(claimedAt);
        expireExhaustedJobs(claimedAt);
        return jdbcClient.sql(
                        """
                        WITH candidate AS (
                            SELECT id
                            FROM knowledge_import_job
                            WHERE attempt_count < :maxAttempts
                              AND cancel_requested_at IS NULL
                              AND available_at <= :now
                              AND (
                                  status = 'PENDING'
                                  OR (status = 'RUNNING' AND lease_until < :now)
                              )
                            ORDER BY available_at, id
                            FOR UPDATE SKIP LOCKED
                            LIMIT 1
                        )
                        UPDATE knowledge_import_job job
                        SET status = 'RUNNING',
                            attempt_count = job.attempt_count + 1,
                            claimed_at = :now,
                            lease_until = :leaseUntil,
                            heartbeat_at = :now,
                            worker_id = :workerId,
                            error_summary = NULL,
                            updated_at = :now
                        FROM candidate
                        WHERE job.id = candidate.id
                        RETURNING job.*
                        """)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", claimedAt)
                .param("leaseUntil", claimedAt.plus(leaseDuration))
                .param("workerId", workerId)
                .query(this::mapJob)
                .optional();
    }

    /**
     * 为当前工作线程续租。
     *
     * @param job 已领取任务
     * @param now 当前时间
     * @param leaseDuration 新租约时长
     * @return 是否仍拥有租约
     */
    public boolean renewLease(
            ImportJob job,
            Instant now,
            Duration leaseDuration) {
        OffsetDateTime heartbeatAt = now.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET lease_until = :leaseUntil,
                            heartbeat_at = :heartbeatAt,
                            updated_at = :heartbeatAt
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND cancel_requested_at IS NULL
                          AND lease_until >= :heartbeatAt
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .param("heartbeatAt", heartbeatAt)
                .param("leaseUntil", heartbeatAt.plus(leaseDuration))
                .update() == 1;
    }

    /**
     * 在当前导入任务租约的行锁保护下执行一次外部写操作。
     *
     * @param job 已领取导入任务
     * @param action 需要防止过期工作线程执行的操作
     */
    @Transactional
    public void executeWithLease(ImportJob job, Runnable action) {
        boolean owned = jdbcClient.sql(
                        """
                        SELECT id
                        FROM knowledge_import_job
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND cancel_requested_at IS NULL
                          AND lease_until >= CURRENT_TIMESTAMP
                        FOR UPDATE
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .query(Long.class)
                .optional()
                .isPresent();
        if (!owned) {
            throw new CancellationException("知识导入任务租约已失效");
        }
        action.run();
    }

    /**
     * 更新任务处理阶段。
     *
     * @param job 当前任务
     * @param stage 新阶段
     */
    public void updateStage(ImportJob job, String stage) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET stage = :stage,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND cancel_requested_at IS NULL
                          AND lease_until >= CURRENT_TIMESTAMP
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .param("stage", stage)
                .update();
        if (updated != 1) {
            throw new CancellationException("知识导入任务租约已失效");
        }
    }

    /**
     * 完成当前工作线程拥有的任务。
     *
     * @param job 当前任务
     */
    public void complete(ImportJob job) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = 'SUCCEEDED',
                            stage = 'COMPLETED',
                            lease_until = NULL,
                            heartbeat_at = CURRENT_TIMESTAMP,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND cancel_requested_at IS NULL
                          AND lease_until >= CURRENT_TIMESTAMP
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .update();
        if (updated != 1) {
            throw new CancellationException("知识导入任务租约已失效");
        }
    }

    /**
     * 将过期代次任务结束，不影响当前批次状态。
     *
     * @param job 当前任务
     */
    public void discardStale(ImportJob job) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = 'SUCCEEDED',
                            stage = 'COMPLETED',
                            lease_until = NULL,
                            error_summary = '预览代次已失效',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND cancel_requested_at IS NULL
                          AND lease_until >= CURRENT_TIMESTAMP
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .update();
        if (updated != 1) {
            throw new CancellationException("知识导入任务租约已失效");
        }
    }

    /**
     * 将当前工作线程拥有的任务标记为失败。
     *
     * @param job 当前任务
     * @param stage 失败阶段
     * @param summary 脱敏错误摘要
     */
    public void fail(ImportJob job, String stage, String summary) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = 'FAILED',
                            stage = :stage,
                            lease_until = NULL,
                            error_summary = :summary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND cancel_requested_at IS NULL
                          AND lease_until >= CURRENT_TIMESTAMP
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .param("stage", stage)
                .param("summary", summary)
                .update();
        if (updated != 1) {
            throw new CancellationException("知识导入任务租约已失效");
        }
    }

    /**
     * 将失败且未达到上限的任务重新置为待领取。
     *
     * @param jobId 任务主键
     */
    public void retry(long jobId) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = 'PENDING',
                            available_at = CURRENT_TIMESTAMP,
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND status = 'FAILED'
                          AND attempt_count < :maxAttempts
                        """)
                .param("jobId", jobId)
                .param("maxAttempts", MAX_ATTEMPTS)
                .update();
    }

    /**
     * 幂等记录知识导入任务取消请求。
     *
     * @param jobId 任务主键
     * @param administratorId 管理员主键
     * @param reason 取消原因
     * @return 稳定取消结果
     */
    public CancelResult cancelOperationTask(
            long jobId,
            long administratorId,
            String reason) {
        Optional<OperationTask> existing = findOperationTask(jobId);
        if (existing.isEmpty()) {
            return new CancelResult(CancelDecision.NOT_FOUND, null);
        }
        OperationTask task = existing.orElseThrow();
        if (task.state() == OperationTaskState.COMPLETED
                || task.state() == OperationTaskState.FAILED
                || task.state() == OperationTaskState.CANCELLED) {
            return new CancelResult(CancelDecision.IDEMPOTENT, task);
        }
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = CASE
                                WHEN status = 'PENDING' THEN 'CANCELLED'
                                ELSE status
                            END,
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
                            claimed_at = CASE
                                WHEN status = 'PENDING' THEN NULL
                                ELSE claimed_at
                            END,
                            lease_until = CASE
                                WHEN status = 'PENDING' THEN NULL
                                ELSE lease_until
                            END,
                            worker_id = CASE
                                WHEN status = 'PENDING' THEN NULL
                                ELSE worker_id
                            END,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND status IN ('PENDING', 'RUNNING')
                        """)
                .param("jobId", jobId)
                .param("administratorId", administratorId)
                .param("reason", reason)
                .update();
        OperationTask refreshed = findOperationTask(jobId).orElse(task);
        if (updated == 1) {
            return new CancelResult(CancelDecision.ACCEPTED, refreshed);
        }
        return refreshed.state() == OperationTaskState.COMPLETED
                || refreshed.state() == OperationTaskState.FAILED
                || refreshed.state() == OperationTaskState.CANCELLED
                || !refreshed.cancellable()
                ? new CancelResult(CancelDecision.IDEMPOTENT, refreshed)
                : new CancelResult(CancelDecision.INVALID_STATE, refreshed);
    }

    /**
     * 在处理阶段边界发现取消请求时收敛为取消终态。
     *
     * @param job 当前租约任务
     * @return 是否已请求并完成取消
     */
    public boolean cancelIfRequested(ImportJob job) {
        return jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = 'CANCELLED',
                            claimed_at = NULL,
                            lease_until = NULL,
                            heartbeat_at = CURRENT_TIMESTAMP,
                            worker_id = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND cancel_requested_at IS NOT NULL
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .update() == 1;
    }

    /**
     * 查询知识导入任务对全局运行总览的贡献。
     *
     * @param query 统一任务查询
     * @return 导入任务贡献
     */
    public OperationTaskContribution findOperationTasks(
            OperationTaskQuery query) {
        List<OperationTask> items = jdbcClient.sql(
                        """
                        SELECT id, batch_id, file_id, status, stage,
                               cancel_requested_at, claimed_at,
                               created_at, updated_at, error_summary
                        FROM knowledge_import_job
                        WHERE (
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
                .param(
                        "from",
                        query.from(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "to",
                        query.to(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "status",
                        query.sourceStatus(),
                        java.sql.Types.VARCHAR)
                .param("limit", query.limit())
                .query((resultSet, rowNumber) ->
                        mapOperationTask(resultSet))
                .list();
        long[] counts = operationCounts(query);
        return new OperationTaskContribution(
                items,
                counts[0],
                new TaskStatusCounts(
                        counts[1],
                        counts[2],
                        counts[3],
                        counts[4],
                        counts[5]),
                0L);
    }

    /**
     * 查询一条知识导入任务的统一详情。
     *
     * @param jobId 任务主键
     * @return 统一任务详情
     */
    public Optional<OperationTask> findOperationTask(long jobId) {
        return jdbcClient.sql(
                        """
                        SELECT id, batch_id, file_id, status, stage,
                               cancel_requested_at, claimed_at,
                               created_at, updated_at, error_summary
                        FROM knowledge_import_job
                        WHERE id = :jobId
                        """)
                .param("jobId", jobId)
                .query((resultSet, rowNumber) ->
                        mapOperationTask(resultSet))
                .optional();
    }

    /**
     * 将耗尽尝试次数的过期任务同步置为失败。
     *
     * @param now 当前时间
     */
    private void expireExhaustedJobs(OffsetDateTime now) {
        jdbcClient.sql(
                        """
                        WITH expired AS (
                            UPDATE knowledge_import_job
                            SET status = 'FAILED',
                                lease_until = NULL,
                                error_summary = '任务执行超过最大尝试次数',
                                updated_at = :now
                            WHERE status = 'RUNNING'
                              AND cancel_requested_at IS NULL
                              AND attempt_count >= :maxAttempts
                              AND lease_until < :now
                            RETURNING batch_id, file_id, generation
                        )
                        UPDATE knowledge_import_file file
                        SET preview_status = 'FAILED',
                            error_summary = '任务执行超过最大尝试次数',
                            updated_at = :now
                        FROM expired
                        WHERE file.id = expired.file_id
                          AND file.batch_id = expired.batch_id
                        """)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", now)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch batch
                        SET status = 'PREVIEW_FAILED',
                            error_summary = '任务执行超过最大尝试次数',
                            updated_at = :now
                        WHERE EXISTS (
                            SELECT 1
                            FROM knowledge_import_file file
                            WHERE file.batch_id = batch.id
                              AND file.preview_status = 'FAILED'
                        )
                          AND batch.status = 'PREVIEWING'
                        """)
                .param("now", now)
                .update();
    }

    /**
     * 将排队或租约过期且已请求取消的导入任务优先转为取消终态。
     *
     * @param now 当前时间
     */
    private void settleCancellationRequests(OffsetDateTime now) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = 'CANCELLED',
                            claimed_at = NULL,
                            lease_until = NULL,
                            heartbeat_at = :now,
                            worker_id = NULL,
                            updated_at = :now
                        WHERE cancel_requested_at IS NOT NULL
                          AND (
                              status = 'PENDING'
                              OR (
                                  status = 'RUNNING'
                                  AND lease_until < :now
                              )
                          )
                        """)
                .param("now", now)
                .update();
    }

    /**
     * 统计知识导入任务各统一状态数量。
     *
     * @param query 统一查询条件
     * @return 总数和五种状态计数
     */
    private long[] operationCounts(OperationTaskQuery query) {
        return jdbcClient.sql(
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
                        FROM knowledge_import_job
                        WHERE (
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
                .param(
                        "from",
                        query.from(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "to",
                        query.to(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "status",
                        query.sourceStatus(),
                        java.sql.Types.VARCHAR)
                .query((resultSet, rowNumber) -> new long[]{
                        resultSet.getLong("total"),
                        resultSet.getLong("queued"),
                        resultSet.getLong("running"),
                        resultSet.getLong("failed"),
                        resultSet.getLong("cancelled"),
                        resultSet.getLong("completed")})
                .single();
    }

    /**
     * 将知识导入任务查询行转换为统一详情。
     *
     * @param resultSet 查询结果
     * @return 统一任务详情
     * @throws SQLException 字段读取失败
     */
    private OperationTask mapOperationTask(ResultSet resultSet)
            throws SQLException {
        String status = resultSet.getString("status");
        OperationTaskState state = switch (status) {
            case "PENDING" -> OperationTaskState.QUEUED;
            case "RUNNING" -> OperationTaskState.RUNNING;
            case "FAILED" -> OperationTaskState.FAILED;
            case "CANCELLED" -> OperationTaskState.CANCELLED;
            default -> OperationTaskState.COMPLETED;
        };
        OffsetDateTime claimedAt = resultSet.getObject(
                "claimed_at",
                OffsetDateTime.class);
        OffsetDateTime createdAt = resultSet.getObject(
                "created_at",
                OffsetDateTime.class);
        OffsetDateTime updatedAt = resultSet.getObject(
                "updated_at",
                OffsetDateTime.class);
        Long fileId = resultSet.getObject("file_id", Long.class);
        return new OperationTask(
                "KNOWLEDGE_IMPORT_JOB",
                resultSet.getLong("id"),
                state,
                status,
                resultSet.getString("stage"),
                null,
                null,
                fileId == null
                        ? "KNOWLEDGE_IMPORT_BATCH"
                        : "KNOWLEDGE_IMPORT_FILE",
                Long.toString(fileId == null
                        ? resultSet.getLong("batch_id")
                        : fileId),
                createdAt,
                claimedAt,
                state == OperationTaskState.COMPLETED
                                || state == OperationTaskState.FAILED
                                || state == OperationTaskState.CANCELLED
                        ? updatedAt
                        : null,
                updatedAt,
                resultSet.getString("error_summary"),
                ("PENDING".equals(status) || "RUNNING".equals(status))
                        && resultSet.getObject(
                                "cancel_requested_at",
                                OffsetDateTime.class) == null);
    }

    /**
     * 将任务行转换为记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 导入任务
     */
    private ImportJob mapJob(ResultSet resultSet, int rowNumber) throws SQLException {
        return new ImportJob(
                resultSet.getLong("id"),
                resultSet.getLong("batch_id"),
                resultSet.getObject("file_id", Long.class),
                resultSet.getLong("generation"),
                resultSet.getString("job_type"),
                resultSet.getString("status"),
                resultSet.getString("stage"),
                resultSet.getInt("attempt_count"),
                readInstant(resultSet, "claimed_at"),
                readInstant(resultSet, "lease_until"),
                resultSet.getString("worker_id"),
                resultSet.getString("error_summary"),
                readInstant(resultSet, "cancel_requested_at"));
    }

    /**
     * 读取数据库时间。
     *
     * @param resultSet 查询结果
     * @param columnName 列名
     * @return 时间
     */
    private Instant readInstant(ResultSet resultSet, String columnName)
            throws SQLException {
        OffsetDateTime value = resultSet.getObject(columnName, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    public record ImportJob(
            long id,
            long batchId,
            Long fileId,
            long generation,
            String jobType,
            String status,
            String stage,
            int attemptCount,
            Instant claimedAt,
            Instant leaseUntil,
            String workerId,
            String errorSummary,
            Instant cancelRequestedAt) {

        /**
         * 兼容尚未读取取消请求字段的导入任务构造方式。
         *
         * @param id 任务主键
         * @param batchId 批次主键
         * @param fileId 文件主键
         * @param generation 预览代次
         * @param jobType 任务类型
         * @param status 任务状态
         * @param stage 当前阶段
         * @param attemptCount 尝试次数
         * @param claimedAt 领取时间
         * @param leaseUntil 租约截止时间
         * @param workerId 工作线程
         * @param errorSummary 错误摘要
         */
        public ImportJob(
                long id,
                long batchId,
                Long fileId,
                long generation,
                String jobType,
                String status,
                String stage,
                int attemptCount,
                Instant claimedAt,
                Instant leaseUntil,
                String workerId,
                String errorSummary) {
            this(
                    id,
                    batchId,
                    fileId,
                    generation,
                    jobType,
                    status,
                    stage,
                    attemptCount,
                    claimedAt,
                    leaseUntil,
                    workerId,
                    errorSummary,
                    null);
        }
    }
}
