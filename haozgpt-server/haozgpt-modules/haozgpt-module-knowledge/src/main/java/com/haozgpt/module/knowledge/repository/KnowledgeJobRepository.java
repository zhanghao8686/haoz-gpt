package com.haozgpt.module.knowledge.repository;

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
        expireExhaustedJobs(claimedAt);
        return jdbcClient.sql(
                        """
                        WITH candidate AS (
                            SELECT id
                            FROM knowledge_job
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
                resultSet.getObject("target_embedding_model_config_id", Long.class));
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
            Long targetEmbeddingModelConfigId) {
    }
}
