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

@Repository
public class KnowledgeJobRepository {

    private static final int MAX_ATTEMPTS = 3;

    private final JdbcClient jdbcClient;

    /**
     * 创建知识处理任务仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public KnowledgeJobRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 以数据库行锁领取一条待处理或租约过期任务。
     *
     * @param workerId 工作线程标识
     * @param now 当前时间
     * @param leaseDuration 租约时长
     * @return 已领取任务
     */
    @Transactional
    public Optional<KnowledgeJob> claimNext(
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
                            FROM knowledge_job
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
                        UPDATE knowledge_job job
                        SET status = 'RUNNING',
                            attempt_count = job.attempt_count + 1,
                            claimed_at = :now,
                            lease_until = :leaseUntil,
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
     * 仅由当前领取者续租，避免过期工作线程恢复后重新取得所有权。
     *
     * @param job 已领取任务
     * @param now 当前时间
     * @param leaseDuration 新租约时长
     * @return 是否仍持有租约
     */
    public boolean renewLease(
            KnowledgeJob job,
            Instant now,
            Duration leaseDuration) {
        OffsetDateTime heartbeatAt = now.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE knowledge_job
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
     * 在当前任务租约的数据库行锁保护下执行一次外部写操作。
     *
     * @param job 已领取任务
     * @param action 需要防止过期工作线程执行的操作
     */
    @Transactional
    public void executeWithLease(KnowledgeJob job, Runnable action) {
        boolean owned = jdbcClient.sql(
                        """
                        SELECT id
                        FROM knowledge_job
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
            throw new CancellationException("知识任务租约已失效");
        }
        action.run();
    }

    /**
     * 将未超过尝试上限的失败任务重新置为待处理。
     *
     * @param jobId 任务主键
     */
    public void retry(long jobId) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_job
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
     * 幂等记录知识任务取消请求。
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
                        UPDATE knowledge_job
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
    public boolean cancelIfRequested(KnowledgeJob job) {
        return jdbcClient.sql(
                        """
                        UPDATE knowledge_job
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
     * 查询知识任务对全局运行总览的贡献。
     *
     * @param query 统一任务查询
     * @return 知识任务贡献
     */
    public OperationTaskContribution findOperationTasks(
            OperationTaskQuery query) {
        List<OperationTask> items = jdbcClient.sql(
                        """
                        SELECT id, document_id, status, stage,
                               cancel_requested_at, claimed_at,
                               created_at, updated_at, error_summary
                        FROM knowledge_job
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
     * 查询一条知识任务的统一详情。
     *
     * @param jobId 任务主键
     * @return 统一任务详情
     */
    public Optional<OperationTask> findOperationTask(long jobId) {
        return jdbcClient.sql(
                        """
                        SELECT id, document_id, status, stage,
                               cancel_requested_at, claimed_at,
                               created_at, updated_at, error_summary
                        FROM knowledge_job
                        WHERE id = :jobId
                        """)
                .param("jobId", jobId)
                .query((resultSet, rowNumber) ->
                        mapOperationTask(resultSet))
                .optional();
    }

    /**
     * 将已耗尽尝试次数且租约过期的任务转入失败终态。
     *
     * @param now 当前数据库时间
     */
    private void expireExhaustedJobs(OffsetDateTime now) {
        List<ExpiredJob> expiredJobs = jdbcClient.sql(
                        """
                        SELECT job.id, job.document_id, document.knowledge_base_id,
                               job.job_type, job.stage, job.index_version,
                               job.target_embedding_model_config_id
                        FROM knowledge_job job
                        JOIN knowledge_document document ON document.id = job.document_id
                        WHERE job.status = 'RUNNING'
                          AND job.cancel_requested_at IS NULL
                          AND job.attempt_count >= :maxAttempts
                          AND job.lease_until < :now
                        FOR UPDATE OF job SKIP LOCKED
                        """)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", now)
                .query((resultSet, rowNumber) -> new ExpiredJob(
                        resultSet.getLong("id"),
                        resultSet.getLong("document_id"),
                        resultSet.getLong("knowledge_base_id"),
                        resultSet.getString("job_type"),
                        resultSet.getString("stage"),
                        resultSet.getLong("index_version"),
                        resultSet.getObject(
                                "target_embedding_model_config_id",
                                Long.class)))
                .list();
        for (ExpiredJob expiredJob : expiredJobs) {
            expireJob(expiredJob, now);
        }
    }

    /**
     * 同步结束一条耗尽尝试次数的任务及其业务状态。
     *
     * @param job 过期任务
     * @param now 当前数据库时间
     */
    private void expireJob(ExpiredJob job, OffsetDateTime now) {
        String summary = "任务执行超过最大尝试次数";
        if (!"DELETE_DOCUMENT".equals(job.jobType())) {
            jdbcClient.sql(
                            """
                            UPDATE knowledge_index_version
                            SET status = 'FAILED',
                                error_summary = :summary
                            WHERE knowledge_base_id = :knowledgeBaseId
                              AND version = :indexVersion
                              AND status = 'BUILDING'
                            """)
                    .param("knowledgeBaseId", job.knowledgeBaseId())
                    .param("indexVersion", job.indexVersion())
                    .param("summary", summary)
                    .update();
        }
        if ("REBUILD_INDEX".equals(job.jobType())
                && job.targetEmbeddingModelConfigId() != null) {
            jdbcClient.sql(
                            """
                            UPDATE knowledge_base
                            SET embedding_rebuild_status = 'FAILED',
                                embedding_rebuild_error_summary = :summary
                            WHERE id = :knowledgeBaseId
                              AND pending_embedding_model_config_id = :targetModelConfigId
                            """)
                    .param("knowledgeBaseId", job.knowledgeBaseId())
                    .param("targetModelConfigId", job.targetEmbeddingModelConfigId())
                    .param("summary", summary)
                    .update();
        } else if ("DELETE_DOCUMENT".equals(job.jobType())) {
            jdbcClient.sql(
                            """
                            UPDATE knowledge_document
                            SET processing_status = 'DELETE_FAILED',
                                failed_stage = :stage,
                                error_summary = :summary,
                                updated_at = :now
                            WHERE id = :documentId
                            """)
                    .param("documentId", job.documentId())
                    .param("stage", job.stage())
                    .param("summary", summary)
                    .param("now", now)
                    .update();
        } else {
            jdbcClient.sql(
                            """
                            UPDATE knowledge_document
                            SET processing_status = 'FAILED',
                                failed_stage = :stage,
                                error_summary = :summary
                            WHERE id = :documentId
                            """)
                    .param("documentId", job.documentId())
                    .param("stage", job.stage())
                    .param("summary", summary)
                    .update();
        }
        jdbcClient.sql(
                        """
                        UPDATE knowledge_job
                        SET status = 'FAILED',
                            lease_until = NULL,
                            error_summary = :summary,
                            updated_at = :now
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                        """)
                .param("jobId", job.id())
                .param("summary", summary)
                .param("now", now)
                .update();
    }

    /**
     * 将排队或租约过期且已请求取消的任务优先转为取消终态。
     *
     * @param now 当前时间
     */
    private void settleCancellationRequests(OffsetDateTime now) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_job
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
     * 统计知识任务各统一状态数量。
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
                        FROM knowledge_job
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
     * 将知识任务查询行转换为统一详情。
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
        return new OperationTask(
                "KNOWLEDGE_JOB",
                resultSet.getLong("id"),
                state,
                status,
                resultSet.getString("stage"),
                null,
                null,
                "KNOWLEDGE_DOCUMENT",
                Long.toString(resultSet.getLong("document_id")),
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
     * 将数据库行转换为任务记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 任务记录
     */
    private KnowledgeJob mapJob(ResultSet resultSet, int rowNumber) throws SQLException {
        return new KnowledgeJob(
                resultSet.getLong("id"),
                resultSet.getLong("document_id"),
                resultSet.getString("job_type"),
                resultSet.getString("status"),
                resultSet.getString("stage"),
                resultSet.getLong("index_version"),
                resultSet.getInt("attempt_count"),
                readInstant(resultSet, "claimed_at"),
                readInstant(resultSet, "lease_until"),
                resultSet.getString("worker_id"),
                resultSet.getString("error_summary"),
                resultSet.getObject("target_embedding_model_config_id", Long.class),
                readInstant(resultSet, "cancel_requested_at"));
    }

    /**
     * 将 PostgreSQL 带时区时间转换为 Java 瞬时时间。
     *
     * @param resultSet 查询结果
     * @param columnName 列名
     * @return 瞬时时间，数据库为空时返回空
     */
    private Instant readInstant(ResultSet resultSet, String columnName) throws SQLException {
        OffsetDateTime value = resultSet.getObject(columnName, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record ExpiredJob(
            long id,
            long documentId,
            long knowledgeBaseId,
            String jobType,
            String stage,
            long indexVersion,
            Long targetEmbeddingModelConfigId) {
    }

    public record KnowledgeJob(
            long id,
            long documentId,
            String jobType,
            String status,
            String stage,
            long indexVersion,
            int attemptCount,
            Instant claimedAt,
            Instant leaseUntil,
            String workerId,
            String errorSummary,
            Long targetEmbeddingModelConfigId,
            Instant cancelRequestedAt) {

        /**
         * 兼容尚未读取取消请求字段的任务构造方式。
         *
         * @param id 任务主键
         * @param documentId 文档主键
         * @param jobType 任务类型
         * @param status 任务状态
         * @param stage 当前阶段
         * @param indexVersion 索引版本
         * @param attemptCount 尝试次数
         * @param claimedAt 领取时间
         * @param leaseUntil 租约截止时间
         * @param workerId 工作线程
         * @param errorSummary 错误摘要
         * @param targetEmbeddingModelConfigId 目标模型配置
         */
        public KnowledgeJob(
                long id,
                long documentId,
                String jobType,
                String status,
                String stage,
                long indexVersion,
                int attemptCount,
                Instant claimedAt,
                Instant leaseUntil,
                String workerId,
                String errorSummary,
                Long targetEmbeddingModelConfigId) {
            this(
                    id,
                    documentId,
                    jobType,
                    status,
                    stage,
                    indexVersion,
                    attemptCount,
                    claimedAt,
                    leaseUntil,
                    workerId,
                    errorSummary,
                    targetEmbeddingModelConfigId,
                    null);
        }
    }
}
