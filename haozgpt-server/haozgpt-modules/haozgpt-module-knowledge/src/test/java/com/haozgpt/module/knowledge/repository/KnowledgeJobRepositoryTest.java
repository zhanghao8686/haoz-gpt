package com.haozgpt.module.knowledge.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class KnowledgeJobRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private KnowledgeJobRepository repository;

    /**
     * 每个测试前重建最小任务表和文档记录。
     */
    @BeforeEach
    void resetDatabase() {
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_job").update();
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_index_version").update();
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_document").update();
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_base").update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_base (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            pending_embedding_model_config_id BIGINT,
                            embedding_rebuild_status VARCHAR(16) NOT NULL DEFAULT 'IDLE',
                            embedding_rebuild_error_summary VARCHAR(512)
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_document (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            knowledge_base_id BIGINT NOT NULL,
                            processing_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                            failed_stage VARCHAR(32),
                            error_summary VARCHAR(512)
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_index_version (
                            knowledge_base_id BIGINT NOT NULL,
                            version BIGINT NOT NULL,
                            status VARCHAR(16) NOT NULL,
                            error_summary VARCHAR(512),
                            PRIMARY KEY (knowledge_base_id, version)
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_job (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            document_id BIGINT NOT NULL,
                            job_type VARCHAR(32) NOT NULL,
                            status VARCHAR(16) NOT NULL,
                            stage VARCHAR(32) NOT NULL,
                            index_version BIGINT NOT NULL,
                            attempt_count INTEGER NOT NULL DEFAULT 0,
                            available_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            claimed_at TIMESTAMPTZ,
                            lease_until TIMESTAMPTZ,
                            heartbeat_at TIMESTAMPTZ,
                            worker_id VARCHAR(100),
                            error_summary VARCHAR(512),
                            target_embedding_model_config_id BIGINT,
                            cancel_requested_at TIMESTAMPTZ,
                            cancelled_by_user_id BIGINT,
                            cancel_reason VARCHAR(500),
                            created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_base DEFAULT VALUES
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_document (knowledge_base_id)
                        VALUES (1)
                        """)
                .update();
        repository = new KnowledgeJobRepository(jdbcClient);
    }

    /**
     * 验证待处理任务只会被一个工作线程领取。
     */
    @Test
    void claimsPendingJobOnce() {
        long jobId = createJob("PENDING", 0, null);
        Instant now = Instant.parse("2026-08-12T04:00:00Z");

        assertThat(repository.claimNext("worker-a", now, Duration.ofMinutes(5)))
                .get()
                .satisfies(job -> {
                    assertThat(job.id()).isEqualTo(jobId);
                    assertThat(job.indexVersion()).isEqualTo(7L);
                });
        assertThat(repository.claimNext("worker-b", now, Duration.ofMinutes(5))).isEmpty();
    }

    /**
     * 验证租约过期的处理中任务可被其他工作线程重新领取。
     */
    @Test
    void reclaimsExpiredRunningJob() {
        Instant now = Instant.parse("2026-08-12T04:00:00Z");
        long jobId = createJob("RUNNING", 1, now.minusSeconds(1));

        var reclaimed = repository.claimNext("worker-b", now, Duration.ofMinutes(5));

        assertThat(reclaimed).isPresent();
        assertThat(reclaimed.get().id()).isEqualTo(jobId);
        assertThat(reclaimed.get().attemptCount()).isEqualTo(2);
        assertThat(reclaimed.get().workerId()).isEqualTo("worker-b");
    }

    /**
     * 验证失败任务在三次上限内可重试，超过上限后不再领取。
     */
    @Test
    void retriesFailureUntilMaximumAttemptCount() {
        long retryableJob = createJob("FAILED", 2, null);
        createJob("FAILED", 3, null);
        repository.retry(retryableJob);

        var claimed = repository.claimNext(
                "worker-a",
                Instant.now().plusSeconds(1),
                Duration.ofMinutes(5));

        assertThat(claimed).isPresent();
        assertThat(claimed.get().id()).isEqualTo(retryableJob);
        assertThat(claimed.get().attemptCount()).isEqualTo(3);
    }

    /**
     * 验证租约重领后旧工作线程不能再续租当前任务。
     */
    @Test
    void fencesLeaseRenewalByWorkerAndAttempt() {
        Instant firstClaimAt = Instant.parse("2026-08-12T04:00:00Z");
        createJob("PENDING", 0, null);
        var firstClaim = repository.claimNext(
                        "worker-a",
                        firstClaimAt,
                        Duration.ofMinutes(5))
                .orElseThrow();
        var secondClaim = repository.claimNext(
                        "worker-b",
                        firstClaimAt.plus(Duration.ofMinutes(6)),
                        Duration.ofMinutes(5))
                .orElseThrow();

        assertThat(repository.renewLease(
                        firstClaim,
                        firstClaimAt.plus(Duration.ofMinutes(6)),
                        Duration.ofMinutes(5)))
                .isFalse();
        assertThat(repository.renewLease(
                        secondClaim,
                        firstClaimAt.plus(Duration.ofMinutes(6)),
                        Duration.ofMinutes(5)))
                .isTrue();
    }

    /**
     * 验证任务重领后旧工作线程不能再执行受保护的外部写操作。
     */
    @Test
    void fencesExternalWriteByWorkerAndAttempt() {
        Instant firstClaimAt = Instant.parse("2026-08-12T04:00:00Z");
        createJob("PENDING", 0, null);
        var firstClaim = repository.claimNext(
                        "worker-a",
                        firstClaimAt,
                        Duration.ofMinutes(5))
                .orElseThrow();
        repository.claimNext(
                        "worker-b",
                        firstClaimAt.plus(Duration.ofMinutes(6)),
                        Duration.ofMinutes(5))
                .orElseThrow();
        AtomicBoolean executed = new AtomicBoolean(false);

        assertThatThrownBy(() -> repository.executeWithLease(
                        firstClaim,
                        () -> executed.set(true)))
                .isInstanceOf(CancellationException.class)
                .hasMessage("知识任务租约已失效");
        assertThat(executed).isFalse();
    }

    /**
     * 验证第三次执行租约过期后任务和文档进入失败终态。
     */
    @Test
    void expiresThirdAttemptInsteadOfLeavingItRunning() {
        Instant now = Instant.parse("2026-08-12T04:00:00Z");
        createBuildingVersion();
        createJob("RUNNING", 3, now.minusSeconds(1));

        assertThat(repository.claimNext("worker-b", now, Duration.ofMinutes(5))).isEmpty();
        assertThat(jdbcClient.sql("SELECT status FROM knowledge_job")
                        .query(String.class)
                        .single())
                .isEqualTo("FAILED");
        assertThat(jdbcClient.sql("SELECT processing_status FROM knowledge_document")
                        .query(String.class)
                        .single())
                .isEqualTo("FAILED");
        assertThat(jdbcClient.sql("SELECT status FROM knowledge_index_version")
                        .query(String.class)
                        .single())
                .isEqualTo("FAILED");
    }

    /**
     * 验证第三次模型重建租约过期后解除知识库运行中状态。
     */
    @Test
    void expiresThirdEmbeddingRebuildAttempt() {
        Instant now = Instant.parse("2026-08-12T04:00:00Z");
        createBuildingVersion();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_base
                        SET pending_embedding_model_config_id = 12,
                            embedding_rebuild_status = 'RUNNING'
                        """)
                .update();
        createJob("REBUILD_INDEX", "RUNNING", 3, now.minusSeconds(1), 12L);

        assertThat(repository.claimNext("worker-b", now, Duration.ofMinutes(5))).isEmpty();
        assertThat(jdbcClient.sql("SELECT embedding_rebuild_status FROM knowledge_base")
                        .query(String.class)
                        .single())
                .isEqualTo("FAILED");
        assertThat(jdbcClient.sql("SELECT status FROM knowledge_index_version")
                        .query(String.class)
                        .single())
                .isEqualTo("FAILED");
    }

    /**
     * 验证排队任务取消后不再领取并保留取消审计。
     */
    @Test
    void cancelsPendingJobWithoutClaimingIt() {
        long jobId = createJob("PENDING", 0, null);

        var result = repository.cancelOperationTask(
                jobId,
                7L,
                "管理员停止异常任务");

        assertThat(result.decision().name()).isEqualTo("ACCEPTED");
        assertThat(repository.claimNext(
                        "worker-a",
                        Instant.now().plusSeconds(1),
                        Duration.ofMinutes(5)))
                .isEmpty();
        assertThat(jdbcClient.sql(
                                """
                                SELECT status, cancelled_by_user_id,
                                       cancel_reason
                                FROM knowledge_job
                                WHERE id = :jobId
                                """)
                        .param("jobId", jobId)
                        .query((resultSet, rowNumber) -> java.util.List.of(
                                resultSet.getString("status"),
                                resultSet.getLong("cancelled_by_user_id"),
                                resultSet.getString("cancel_reason")))
                        .single())
                .containsExactly(
                        "CANCELLED",
                        7L,
                        "管理员停止异常任务");
    }

    /**
     * 验证运行任务在阶段边界幂等落为取消终态。
     */
    @Test
    void settlesRunningCancellationAtStageBoundary() {
        Instant now = Instant.now();
        createJob("PENDING", 0, null);
        var claimed = repository.claimNext(
                        "worker-a",
                        now,
                        Duration.ofMinutes(5))
                .orElseThrow();
        repository.cancelOperationTask(
                claimed.id(),
                7L,
                "停止处理中任务");

        assertThat(repository.cancelIfRequested(claimed)).isTrue();
        assertThat(repository.cancelIfRequested(claimed)).isFalse();
        assertThat(jdbcClient.sql(
                                "SELECT status FROM knowledge_job WHERE id = :jobId")
                        .param("jobId", claimed.id())
                        .query(String.class)
                        .single())
                .isEqualTo("CANCELLED");
    }

    /**
     * 验证过期租约即使已耗尽重试，取消请求也优先进入取消终态。
     */
    @Test
    void prioritizesExpiredCancellationOverExhaustionFailure() {
        Instant now = Instant.parse("2026-08-21T04:00:00Z");
        long jobId = createJob("RUNNING", 3, now.minusSeconds(1));
        jdbcClient.sql(
                        """
                        UPDATE knowledge_job
                        SET cancel_requested_at = :now,
                            cancelled_by_user_id = 7,
                            cancel_reason = '停止过期任务'
                        WHERE id = :jobId
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("jobId", jobId)
                .update();

        assertThat(repository.claimNext(
                        "worker-b",
                        now,
                        Duration.ofMinutes(5)))
                .isEmpty();
        assertThat(jdbcClient.sql(
                                "SELECT status FROM knowledge_job WHERE id = :jobId")
                        .param("jobId", jobId)
                        .query(String.class)
                        .single())
                .isEqualTo("CANCELLED");
    }

    /**
     * 创建当前任务对应的构建中索引版本。
     */
    private void createBuildingVersion() {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_index_version (
                            knowledge_base_id, version, status
                        )
                        VALUES (1, 7, 'BUILDING')
                        """)
                .update();
    }

    /**
     * 创建一条指定状态的测试任务。
     *
     * @param status 任务状态
     * @param attemptCount 已尝试次数
     * @param leaseUntil 租约截止时间
     * @return 任务主键
     */
    private long createJob(String status, int attemptCount, Instant leaseUntil) {
        return createJob("PROCESS_DOCUMENT", status, attemptCount, leaseUntil, null);
    }

    /**
     * 创建一条指定类型和状态的测试任务。
     *
     * @param jobType 任务类型
     * @param status 任务状态
     * @param attemptCount 已尝试次数
     * @param leaseUntil 租约截止时间
     * @param targetModelConfigId 目标嵌入模型配置主键
     * @return 任务主键
     */
    private long createJob(
            String jobType,
            String status,
            int attemptCount,
            Instant leaseUntil,
            Long targetModelConfigId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO knowledge_job (
                            document_id, job_type, status, stage, index_version, attempt_count,
                            available_at, lease_until, target_embedding_model_config_id
                        )
                        VALUES (
                            1, :jobType, :status, 'PARSING', 7, :attemptCount,
                            '2026-08-12T03:00:00Z', :leaseUntil, :targetModelConfigId
                        )
                        RETURNING id
                        """)
                .param("jobType", jobType)
                .param("status", status)
                .param("attemptCount", attemptCount)
                .param(
                        "leaseUntil",
                        leaseUntil == null ? null : leaseUntil.atOffset(ZoneOffset.UTC))
                .param("targetModelConfigId", targetModelConfigId)
                .query(Long.class)
                .single();
    }
}
