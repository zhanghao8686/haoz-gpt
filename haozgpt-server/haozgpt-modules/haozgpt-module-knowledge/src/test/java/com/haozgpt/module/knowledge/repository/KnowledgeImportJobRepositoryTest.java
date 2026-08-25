package com.haozgpt.module.knowledge.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.CancellationException;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class KnowledgeImportJobRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private KnowledgeImportJobRepository repository;

    /**
     * 每个测试前重建导入任务所需的最小真实表结构。
     */
    @BeforeEach
    void resetDatabase() {
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_import_job").update();
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_import_file").update();
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_import_batch").update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_import_batch (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            status VARCHAR(20) NOT NULL,
                            error_summary VARCHAR(512),
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_import_file (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            batch_id BIGINT NOT NULL,
                            preview_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                            error_summary VARCHAR(512),
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_import_job (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            batch_id BIGINT NOT NULL,
                            file_id BIGINT,
                            generation BIGINT NOT NULL,
                            job_type VARCHAR(16) NOT NULL,
                            status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                            stage VARCHAR(32) NOT NULL DEFAULT 'VALIDATING',
                            attempt_count INTEGER NOT NULL DEFAULT 0,
                            available_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            claimed_at TIMESTAMPTZ,
                            lease_until TIMESTAMPTZ,
                            heartbeat_at TIMESTAMPTZ,
                            worker_id VARCHAR(100),
                            error_summary VARCHAR(512),
                            cancel_requested_at TIMESTAMPTZ,
                            cancelled_by_user_id BIGINT,
                            cancel_reason VARCHAR(500),
                            created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        repository = new KnowledgeImportJobRepository(jdbcClient);
    }

    /**
     * 验证待处理任务只领取一次，当前所有者可以在租约有效期内续租。
     */
    @Test
    void claimsPendingJobOnceAndRenewsOwnedLease() {
        long batchId = createBatch("PREVIEWING");
        long fileId = createFile(batchId, "PENDING");
        long jobId = createJob(batchId, fileId, "PENDING", 0, null, null);
        Instant claimedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        var claimed = repository.claimNext(
                        "worker-a",
                        claimedAt,
                        Duration.ofMinutes(5))
                .orElseThrow();

        assertThat(claimed.id()).isEqualTo(jobId);
        assertThat(claimed.attemptCount()).isEqualTo(1);
        assertThat(claimed.workerId()).isEqualTo("worker-a");
        assertThat(repository.claimNext(
                        "worker-b",
                        claimedAt,
                        Duration.ofMinutes(5)))
                .isEmpty();

        Instant heartbeatAt = claimedAt.plus(Duration.ofMinutes(1));
        assertThat(repository.renewLease(
                        claimed,
                        heartbeatAt,
                        Duration.ofMinutes(5)))
                .isTrue();
        assertThat(readJobInstant(jobId, "heartbeat_at")).isEqualTo(heartbeatAt);
        assertThat(readJobInstant(jobId, "lease_until"))
                .isEqualTo(heartbeatAt.plus(Duration.ofMinutes(5)));
    }

    /**
     * 验证租约过期后新工作线程可以重领，旧工作线程不能完成任务。
     */
    @Test
    void reclaimsExpiredLeaseAndRejectsOldWorkerCompletion() {
        long batchId = createBatch("PREVIEWING");
        long fileId = createFile(batchId, "PENDING");
        createJob(batchId, fileId, "PENDING", 0, null, null);
        Instant firstClaimAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var firstClaim = repository.claimNext(
                        "worker-a",
                        firstClaimAt,
                        Duration.ofMinutes(1))
                .orElseThrow();

        var secondClaim = repository.claimNext(
                        "worker-b",
                        firstClaimAt.plus(Duration.ofMinutes(2)),
                        Duration.ofMinutes(5))
                .orElseThrow();

        assertThat(secondClaim.attemptCount()).isEqualTo(2);
        assertThat(secondClaim.workerId()).isEqualTo("worker-b");
        assertThatThrownBy(() -> repository.complete(firstClaim))
                .isInstanceOf(CancellationException.class)
                .hasMessage("知识导入任务租约已失效");

        repository.complete(secondClaim);
        assertThat(readJobString(secondClaim.id(), "status")).isEqualTo("SUCCEEDED");
    }

    /**
     * 验证已经到期的租约即使尚未被重领，也不能续租或完成任务。
     */
    @Test
    void rejectsRenewalAndCompletionAfterLeaseExpires() {
        long batchId = createBatch("PREVIEWING");
        long fileId = createFile(batchId, "PENDING");
        createJob(batchId, fileId, "PENDING", 0, null, null);
        Instant expiredClaimAt = Instant.now()
                .minus(Duration.ofMinutes(2))
                .truncatedTo(ChronoUnit.MILLIS);
        var expiredClaim = repository.claimNext(
                        "worker-a",
                        expiredClaimAt,
                        Duration.ofMinutes(1))
                .orElseThrow();
        Instant currentTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        assertThat(repository.renewLease(
                        expiredClaim,
                        currentTime,
                        Duration.ofMinutes(5)))
                .isFalse();
        assertThatThrownBy(() -> repository.complete(expiredClaim))
                .isInstanceOf(CancellationException.class)
                .hasMessage("知识导入任务租约已失效");
    }

    /**
     * 验证第三次执行租约过期后任务、文件和批次共同进入失败终态。
     */
    @Test
    void expiresThirdAttemptAndMarksPreviewFailed() {
        long batchId = createBatch("PREVIEWING");
        long fileId = createFile(batchId, "PROCESSING");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        long jobId = createJob(
                batchId,
                fileId,
                "RUNNING",
                3,
                now.minusSeconds(1),
                "worker-a");

        assertThat(repository.claimNext(
                        "worker-b",
                        now,
                        Duration.ofMinutes(5)))
                .isEmpty();

        assertThat(readJobString(jobId, "status")).isEqualTo("FAILED");
        assertThat(readJobString(jobId, "error_summary"))
                .isEqualTo("任务执行超过最大尝试次数");
        assertThat(readFileString(fileId, "preview_status")).isEqualTo("FAILED");
        assertThat(readFileString(fileId, "error_summary"))
                .isEqualTo("任务执行超过最大尝试次数");
        assertThat(readBatchString(batchId, "status")).isEqualTo("PREVIEW_FAILED");
        assertThat(readBatchString(batchId, "error_summary"))
                .isEqualTo("任务执行超过最大尝试次数");
    }

    /**
     * 验证排队导入任务取消后不再领取并保留取消审计。
     */
    @Test
    void cancelsPendingImportJobWithoutClaimingIt() {
        long batchId = createBatch("PREVIEWING");
        long fileId = createFile(batchId, "PENDING");
        long jobId = createJob(
                batchId,
                fileId,
                "PENDING",
                0,
                null,
                null);

        var result = repository.cancelOperationTask(
                jobId,
                7L,
                "管理员停止导入");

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
                                FROM knowledge_import_job
                                WHERE id = :jobId
                                """)
                        .param("jobId", jobId)
                        .query((resultSet, rowNumber) -> java.util.List.of(
                                resultSet.getString("status"),
                                resultSet.getLong("cancelled_by_user_id"),
                                resultSet.getString("cancel_reason")))
                        .single())
                .containsExactly("CANCELLED", 7L, "管理员停止导入");
    }

    /**
     * 验证运行中的导入任务在阶段边界转为取消终态。
     */
    @Test
    void settlesRunningImportCancellationAtStageBoundary() {
        long batchId = createBatch("PREVIEWING");
        long fileId = createFile(batchId, "PENDING");
        createJob(batchId, fileId, "PENDING", 0, null, null);
        var claimed = repository.claimNext(
                        "worker-a",
                        Instant.now(),
                        Duration.ofMinutes(5))
                .orElseThrow();
        repository.cancelOperationTask(
                claimed.id(),
                7L,
                "停止处理中导入");

        assertThat(repository.cancelIfRequested(claimed)).isTrue();
        assertThat(repository.cancelIfRequested(claimed)).isFalse();
        assertThat(readJobString(claimed.id(), "status"))
                .isEqualTo("CANCELLED");
    }

    /**
     * 验证过期导入租约的取消请求优先于耗尽重试失败。
     */
    @Test
    void prioritizesExpiredImportCancellationOverFailure() {
        long batchId = createBatch("PREVIEWING");
        long fileId = createFile(batchId, "PROCESSING");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        long jobId = createJob(
                batchId,
                fileId,
                "RUNNING",
                3,
                now.minusSeconds(1),
                "worker-a");
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET cancel_requested_at = :now,
                            cancelled_by_user_id = 7,
                            cancel_reason = '停止过期导入'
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
        assertThat(readJobString(jobId, "status")).isEqualTo("CANCELLED");
        assertThat(readFileString(fileId, "preview_status"))
                .isEqualTo("PROCESSING");
        assertThat(readBatchString(batchId, "status"))
                .isEqualTo("PREVIEWING");
    }

    /**
     * 创建导入批次。
     *
     * @param status 批次状态
     * @return 批次主键
     */
    private long createBatch(String status) {
        return jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_batch (status)
                        VALUES (:status)
                        RETURNING id
                        """)
                .param("status", status)
                .query(Long.class)
                .single();
    }

    /**
     * 创建导入文件。
     *
     * @param batchId 批次主键
     * @param previewStatus 预览状态
     * @return 文件主键
     */
    private long createFile(long batchId, String previewStatus) {
        return jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_file (batch_id, preview_status)
                        VALUES (:batchId, :previewStatus)
                        RETURNING id
                        """)
                .param("batchId", batchId)
                .param("previewStatus", previewStatus)
                .query(Long.class)
                .single();
    }

    /**
     * 创建导入任务。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键
     * @param status 任务状态
     * @param attemptCount 已尝试次数
     * @param leaseUntil 租约截止时间
     * @param workerId 工作线程标识
     * @return 任务主键
     */
    private long createJob(
            long batchId,
            long fileId,
            String status,
            int attemptCount,
            Instant leaseUntil,
            String workerId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_job (
                            batch_id, file_id, generation, job_type, status,
                            stage, attempt_count, available_at, lease_until, worker_id
                        )
                        VALUES (
                            :batchId, :fileId, 1, 'PREVIEW', :status,
                            'PARSING', :attemptCount, :availableAt, :leaseUntil, :workerId
                        )
                        RETURNING id
                        """)
                .param("batchId", batchId)
                .param("fileId", fileId)
                .param("status", status)
                .param("attemptCount", attemptCount)
                .param(
                        "availableAt",
                        Instant.now().minus(Duration.ofHours(1)).atOffset(ZoneOffset.UTC))
                .param(
                        "leaseUntil",
                        leaseUntil == null ? null : leaseUntil.atOffset(ZoneOffset.UTC))
                .param("workerId", workerId)
                .query(Long.class)
                .single();
    }

    /**
     * 读取任务字符串字段。
     *
     * @param jobId 任务主键
     * @param columnName 字段名
     * @return 字段值
     */
    private String readJobString(long jobId, String columnName) {
        return jdbcClient.sql(
                        "SELECT %s FROM knowledge_import_job WHERE id = :jobId"
                                .formatted(columnName))
                .param("jobId", jobId)
                .query(String.class)
                .single();
    }

    /**
     * 读取任务时间字段。
     *
     * @param jobId 任务主键
     * @param columnName 字段名
     * @return 字段值
     */
    private Instant readJobInstant(long jobId, String columnName) {
        return jdbcClient.sql(
                        "SELECT %s FROM knowledge_import_job WHERE id = :jobId"
                                .formatted(columnName))
                .param("jobId", jobId)
                .query(java.time.OffsetDateTime.class)
                .single()
                .toInstant();
    }

    /**
     * 读取文件字符串字段。
     *
     * @param fileId 文件主键
     * @param columnName 字段名
     * @return 字段值
     */
    private String readFileString(long fileId, String columnName) {
        return jdbcClient.sql(
                        "SELECT %s FROM knowledge_import_file WHERE id = :fileId"
                                .formatted(columnName))
                .param("fileId", fileId)
                .query(String.class)
                .single();
    }

    /**
     * 读取批次字符串字段。
     *
     * @param batchId 批次主键
     * @param columnName 字段名
     * @return 字段值
     */
    private String readBatchString(long batchId, String columnName) {
        return jdbcClient.sql(
                        "SELECT %s FROM knowledge_import_batch WHERE id = :batchId"
                                .formatted(columnName))
                .param("batchId", batchId)
                .query(String.class)
                .single();
    }
}
