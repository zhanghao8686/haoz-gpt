package com.haozgpt.module.knowledge.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
        expireExhaustedJobs(claimedAt);
        return jdbcClient.sql(
                        """
                        WITH candidate AS (
                            SELECT id
                            FROM knowledge_import_job
                            WHERE attempt_count < :maxAttempts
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
                resultSet.getString("error_summary"));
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
            String errorSummary) {
    }
}
