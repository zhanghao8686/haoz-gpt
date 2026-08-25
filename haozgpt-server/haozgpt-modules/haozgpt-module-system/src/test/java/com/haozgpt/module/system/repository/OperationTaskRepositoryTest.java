package com.haozgpt.module.system.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.module.system.api.OperationsTaskContributor.CancelDecision;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import com.haozgpt.module.system.service.OperationTaskService;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class OperationTaskRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private OperationTaskRepository repository;
    private OperationTaskService service;

    /**
     * 每个测试前重建 System 运维任务最小真实表结构。
     */
    @BeforeEach
    void resetDatabase() {
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        DROP TABLE IF EXISTS sys_archive_batch,
                            sys_storage_cleanup_request,
                            sys_storage_issue, sys_operation_task
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_operation_task (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            task_type VARCHAR(32) NOT NULL,
                            resource_type VARCHAR(64),
                            resource_id VARCHAR(128),
                            status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                            stage VARCHAR(32),
                            progress_current BIGINT NOT NULL DEFAULT 0,
                            progress_total BIGINT,
                            request_json JSONB NOT NULL DEFAULT '{}'::JSONB,
                            result_summary JSONB,
                            attempt_count INTEGER NOT NULL DEFAULT 0,
                            available_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            claimed_at TIMESTAMPTZ,
                            lease_until TIMESTAMPTZ,
                            heartbeat_at TIMESTAMPTZ,
                            worker_id VARCHAR(100),
                            cancel_requested_at TIMESTAMPTZ,
                            cancelled_by_user_id BIGINT,
                            cancel_reason VARCHAR(500),
                            error_summary VARCHAR(512),
                            created_by_user_id BIGINT NOT NULL DEFAULT 1,
                            started_at TIMESTAMPTZ,
                            completed_at TIMESTAMPTZ,
                            created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_storage_issue (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            status VARCHAR(24) NOT NULL,
                            resolution_note TEXT,
                            resolved_by_user_id BIGINT,
                            resolved_at TIMESTAMPTZ,
                            updated_at TIMESTAMPTZ NOT NULL
                                DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_storage_cleanup_request (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            storage_issue_id BIGINT NOT NULL,
                            operation_task_id BIGINT,
                            status VARCHAR(24) NOT NULL,
                            error_summary VARCHAR(512),
                            executed_at TIMESTAMPTZ,
                            updated_at TIMESTAMPTZ NOT NULL
                                DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_archive_batch (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            status VARCHAR(20) NOT NULL,
                            operation_task_id BIGINT,
                            manifest_bucket VARCHAR(128),
                            manifest_object_key VARCHAR(512),
                            manifest_hash CHAR(64),
                            approved_by_user_id BIGINT,
                            approved_at TIMESTAMPTZ,
                            verified_at TIMESTAMPTZ,
                            error_summary VARCHAR(512),
                            completed_at TIMESTAMPTZ,
                            updated_at TIMESTAMPTZ NOT NULL
                                DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        repository = new OperationTaskRepository(jdbcClient);
        service = new OperationTaskService(repository);
    }

    /**
     * 验证 System 自有任务按类型和时间筛选并汇总五种状态。
     */
    @Test
    void filtersAndAggregatesOperationTasks() {
        createTask(
                "STORAGE_SCAN",
                "PENDING",
                0,
                "2026-08-21T08:00:00Z",
                null);
        createTask(
                "STORAGE_SCAN",
                "FAILED",
                1,
                "2026-08-21T09:00:00Z",
                null);
        createTask(
                "ARCHIVE_EXPORT",
                "SUCCEEDED",
                1,
                "2026-08-21T10:00:00Z",
                null);

        var contribution = service.query(new OperationTaskQuery(
                "STORAGE_SCAN",
                OffsetDateTime.parse("2026-08-21T07:30:00Z"),
                OffsetDateTime.parse("2026-08-21T09:30:00Z"),
                null,
                20));

        assertThat(contribution.total()).isEqualTo(2L);
        assertThat(contribution.counts().queued()).isEqualTo(1L);
        assertThat(contribution.counts().failed()).isEqualTo(1L);
        assertThat(contribution.counts().completed()).isZero();
        assertThat(contribution.items())
                .extracting(task -> task.sourceStatus())
                .containsExactly("FAILED", "PENDING");
    }

    /**
     * 验证统一状态筛选同时收窄详情、总数和五态统计。
     */
    @Test
    void filtersOperationTasksByUnifiedState() {
        createTask(
                "STORAGE_SCAN",
                "PENDING",
                0,
                "2026-08-21T08:00:00Z",
                null);
        createTask(
                "STORAGE_SCAN",
                "RUNNING",
                1,
                "2026-08-21T09:00:00Z",
                null);
        createTask(
                "STORAGE_SCAN",
                "SUCCEEDED",
                1,
                "2026-08-21T10:00:00Z",
                "2026-08-21T10:05:00Z");

        var contribution = service.query(new OperationTaskQuery(
                "STORAGE_SCAN",
                null,
                null,
                OperationTaskState.COMPLETED,
                20));

        assertThat(contribution.total()).isEqualTo(1L);
        assertThat(contribution.counts().completed()).isEqualTo(1L);
        assertThat(contribution.counts().queued()).isZero();
        assertThat(contribution.counts().running()).isZero();
        assertThat(contribution.items())
                .extracting(task -> task.sourceStatus())
                .containsExactly("SUCCEEDED");
    }

    /**
     * 验证可取消状态成功取消，终态重复取消保持原完成状态。
     */
    @Test
    void cancelsIdempotentlyWithoutRewritingCompletedTask() {
        long pendingId = createTask(
                "STORAGE_SCAN",
                "PENDING",
                0,
                "2026-08-21T08:00:00Z",
                null);
        long completedId = createTask(
                "ARCHIVE_EXPORT",
                "SUCCEEDED",
                1,
                "2026-08-21T09:00:00Z",
                "2026-08-21T09:05:00Z");

        var accepted = service.cancel(
                "STORAGE_SCAN",
                pendingId,
                7L,
                "停止扫描");
        var repeated = service.cancel(
                "STORAGE_SCAN",
                pendingId,
                8L,
                "重复停止");
        var completed = service.cancel(
                "ARCHIVE_EXPORT",
                completedId,
                7L,
                "停止已完成任务");

        assertThat(accepted.decision().name()).isEqualTo("ACCEPTED");
        assertThat(repeated.decision().name()).isEqualTo("IDEMPOTENT");
        assertThat(completed.decision().name()).isEqualTo("IDEMPOTENT");
        assertThat(jdbcClient.sql(
                                """
                                SELECT cancelled_by_user_id, cancel_reason
                                FROM sys_operation_task
                                WHERE id = :id
                                """)
                        .param("id", pendingId)
                        .query((resultSet, rowNumber) -> java.util.List.of(
                                resultSet.getLong("cancelled_by_user_id"),
                                resultSet.getString("cancel_reason")))
                        .single())
                .containsExactly(7L, "停止扫描");
        assertThat(jdbcClient.sql(
                                """
                                SELECT status, completed_at
                                FROM sys_operation_task
                                WHERE id = :id
                                """)
                        .param("id", completedId)
                        .query((resultSet, rowNumber) -> java.util.List.of(
                                resultSet.getString("status"),
                                resultSet.getObject(
                                        "completed_at",
                                        OffsetDateTime.class)))
                        .single())
                .containsExactly(
                        "SUCCEEDED",
                        OffsetDateTime.parse("2026-08-21T09:05:00Z"));
    }

    /**
     * 验证 purge 前取消未验证归档导出会清理清单和执行态。
     */
    @Test
    void clearsUnverifiedArchiveBatchWhenCancelledBeforePurge() {
        for (String batchStatus : java.util.List.of(
                "APPROVED",
                "EXPORTING")) {
            long taskId = createTask(
                    "ARCHIVE_EXPORT",
                    "PENDING",
                    0,
                    "2026-08-21T08:00:00Z",
                    null);
            long batchId = createExecutableArchiveBatchForTask(
                    taskId,
                    batchStatus);

            assertThat(service.cancel(
                    "ARCHIVE_EXPORT",
                    taskId,
                    7L,
                    "停止归档").decision())
                    .isEqualTo(CancelDecision.ACCEPTED);
            assertThat(readArchiveBatchResetState(batchId))
                    .isEqualTo(new ArchiveBatchResetState(
                            "PREVIEWED",
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null));
        }
    }

    /**
     * 验证取消已验证归档导出时保留清单定位和验证结果。
     */
    @Test
    void preservesVerifiedManifestWhenArchiveExportIsCancelled() {
        long taskId = createTask(
                "ARCHIVE_EXPORT",
                "PENDING",
                0,
                "2026-08-21T08:00:00Z",
                null);
        long batchId = createExecutableArchiveBatchForTask(
                taskId,
                "VERIFIED");

        assertThat(service.cancel(
                "ARCHIVE_EXPORT",
                taskId,
                7L,
                "停止归档").decision())
                .isEqualTo(CancelDecision.ACCEPTED);
        assertThat(readArchiveBatchResetState(batchId))
                .isEqualTo(new ArchiveBatchResetState(
                        "PREVIEWED",
                        null,
                        "archive-bucket",
                        "archive/manifest.json",
                        "a".repeat(64),
                        null,
                        null,
                        OffsetDateTime.parse("2026-08-21T08:10:00Z"),
                        null,
                        null));
    }

    /**
     * 验证批次已进入 purge 时即使任务阶段滞后也拒绝取消。
     */
    @Test
    void rejectsArchiveExportCancellationWhenBatchIsPurging() {
        long taskId = createTask(
                "ARCHIVE_EXPORT",
                "RUNNING",
                1,
                "2026-08-21T08:00:00Z",
                null);
        createExecutableArchiveBatchForTask(taskId, "PURGING");

        assertThat(service.cancel(
                "ARCHIVE_EXPORT",
                taskId,
                7L,
                "停止归档").decision())
                .isEqualTo(CancelDecision.INVALID_STATE);
        assertThat(readStatus(taskId)).isEqualTo("RUNNING");
    }

    /**
     * 验证取消清理任务会幂等失败申请、保留未执行语义并重开问题。
     */
    @Test
    void cancelsStorageCleanupAndReopensIssueIdempotently() {
        long taskId = createTask(
                "STORAGE_CLEANUP",
                "PENDING",
                0,
                "2026-08-21T08:00:00Z",
                null);
        long cleanupId = createCleanupForTask(
                taskId,
                "WAITING_RETENTION");

        var accepted = service.cancel(
                "STORAGE_CLEANUP",
                taskId,
                7L,
                "停止清理");
        var repeated = service.cancel(
                "STORAGE_CLEANUP",
                taskId,
                8L,
                "重复停止");

        assertThat(accepted.decision().name()).isEqualTo("ACCEPTED");
        assertThat(repeated.decision().name()).isEqualTo("IDEMPOTENT");
        assertThat(readCleanupState(cleanupId)).isEqualTo(
                new CleanupState(
                        "FAILED",
                        "storage-cleanup-cancelled",
                        null,
                        "OPEN",
                        null,
                        null));
    }

    /**
     * 验证清理任务耗尽重试后幂等失败申请并重开问题。
     */
    @Test
    void expiresStorageCleanupAndReopensIssueIdempotently() {
        Instant now = Instant.parse("2026-08-21T10:00:00Z");
        long taskId = createTask(
                "STORAGE_CLEANUP",
                "RUNNING",
                3,
                "2026-08-21T08:00:00Z",
                null);
        setLease(taskId, now.minusSeconds(1), null);
        long cleanupId = createCleanupForTask(taskId, "RUNNING");

        assertThat(repository.claimNext(
                        "STORAGE_CLEANUP",
                        "worker-b",
                        now,
                        Duration.ofMinutes(5)))
                .isEmpty();
        assertThat(repository.claimNext(
                        "STORAGE_CLEANUP",
                        "worker-b",
                        now.plusSeconds(1),
                        Duration.ofMinutes(5)))
                .isEmpty();

        assertThat(readStatus(taskId)).isEqualTo("FAILED");
        assertThat(readCleanupState(cleanupId)).isEqualTo(
                new CleanupState(
                        "FAILED",
                        "storage-cleanup-attempts-exhausted",
                        null,
                        "OPEN",
                        null,
                        null));
    }

    /**
     * 验证归档清理耗尽重试后批次进入可修复恢复的失败终态。
     */
    @Test
    void failsPurgingArchiveBatchWhenRetriesAreExhausted() {
        Instant now = Instant.parse("2026-08-21T10:00:00Z");
        long taskId = createTask(
                "ARCHIVE_EXPORT",
                "RUNNING",
                3,
                "2026-08-21T08:00:00Z",
                null);
        setLease(taskId, now.minusSeconds(1), null);
        long batchId = createArchiveBatchForTask(taskId, "PURGING");

        assertThat(repository.claimNext(
                        "ARCHIVE_EXPORT",
                        "worker-b",
                        now,
                        Duration.ofMinutes(5)))
                .isEmpty();

        assertThat(readStatus(taskId)).isEqualTo("FAILED");
        assertThat(readArchiveBatchState(batchId)).isEqualTo(
                new ArchiveBatchState(
                        "FAILED",
                        "archive-export-attempts-exhausted",
                        now.atOffset(ZoneOffset.UTC)));
    }

    /**
     * 验证其他任务类型的终态转换不会联动存储清理状态。
     */
    @Test
    void doesNotTouchStorageCleanupForOtherTaskTypes() {
        long cancelledTaskId = createTask(
                "STORAGE_SCAN",
                "PENDING",
                0,
                "2026-08-21T08:00:00Z",
                null);
        long cancelledCleanupId = createCleanupForTask(
                cancelledTaskId,
                "WAITING_RETENTION");

        assertThat(repository.cancel(
                "STORAGE_SCAN",
                cancelledTaskId,
                7L,
                "停止扫描")).isTrue();

        assertThat(readCleanupState(cancelledCleanupId)).isEqualTo(
                activeCleanupState("WAITING_RETENTION"));

        Instant now = Instant.parse("2026-08-21T10:00:00Z");
        long exhaustedTaskId = createTask(
                "STORAGE_SCAN",
                "RUNNING",
                3,
                "2026-08-21T08:00:00Z",
                null);
        setLease(exhaustedTaskId, now.minusSeconds(1), null);
        long exhaustedCleanupId = createCleanupForTask(
                exhaustedTaskId,
                "RUNNING");

        assertThat(repository.claimNext(
                        "STORAGE_SCAN",
                        "worker-b",
                        now,
                        Duration.ofMinutes(5)))
                .isEmpty();
        assertThat(readCleanupState(exhaustedCleanupId)).isEqualTo(
                activeCleanupState("RUNNING"));
    }

    /**
     * 创建未受任务终态影响的活动清理状态期望。
     *
     * @param cleanupStatus 清理状态
     * @return 活动清理状态
     */
    private CleanupState activeCleanupState(String cleanupStatus) {
        return new CleanupState(
                cleanupStatus,
                null,
                null,
                "CLEANUP_REQUESTED",
                null,
                null);
    }

    /**
     * 验证过期租约可重领，耗尽重试后失败，取消请求优先落取消。
     */
    @Test
    void recoversExpiresOrCancelsExpiredLeasesByPriority() {
        Instant now = Instant.parse("2026-08-21T10:00:00Z");
        long retryableId = createTask(
                "STORAGE_SCAN",
                "RUNNING",
                1,
                "2026-08-21T08:00:00Z",
                null);
        setLease(retryableId, now.minusSeconds(1), null);

        var reclaimed = repository.claimNext(
                        "STORAGE_SCAN",
                        "worker-b",
                        now,
                        Duration.ofMinutes(5))
                .orElseThrow();
        assertThat(reclaimed.id()).isEqualTo(retryableId);
        assertThat(reclaimed.attemptCount()).isEqualTo(2);

        jdbcClient.sql("TRUNCATE sys_operation_task RESTART IDENTITY").update();
        long exhaustedId = createTask(
                "STORAGE_SCAN",
                "RUNNING",
                3,
                "2026-08-21T08:00:00Z",
                null);
        setLease(exhaustedId, now.minusSeconds(1), null);
        assertThat(repository.claimNext(
                        "STORAGE_SCAN",
                        "worker-b",
                        now,
                        Duration.ofMinutes(5)))
                .isEmpty();
        assertThat(readStatus(exhaustedId)).isEqualTo("FAILED");

        jdbcClient.sql("TRUNCATE sys_operation_task RESTART IDENTITY").update();
        long cancelledId = createTask(
                "STORAGE_SCAN",
                "RUNNING",
                3,
                "2026-08-21T08:00:00Z",
                null);
        setLease(
                cancelledId,
                now.minusSeconds(1),
                now.minusSeconds(5));
        assertThat(repository.claimNext(
                        "STORAGE_SCAN",
                        "worker-b",
                        now,
                        Duration.ofMinutes(5)))
                .isEmpty();
        assertThat(readStatus(cancelledId)).isEqualTo("CANCELLED");
    }

    /**
     * 验证治理任务可按可用时间创建，并且只有当前租约 Worker 能写入终态。
     */
    @Test
    void createsAndSettlesGovernanceTaskWithLeaseOwnership() {
        Instant availableAt = Instant.parse("2026-08-22T10:00:00Z");
        long taskId = repository.create(
                "STORAGE_CLEANUP",
                "STORAGE_CLEANUP_REQUEST",
                "41",
                "{\"cleanupRequestId\":41}",
                availableAt,
                7L);

        assertThat(repository.claimNext(
                        "STORAGE_CLEANUP",
                        "worker-a",
                        availableAt,
                        Duration.ofMinutes(5)))
                .get()
                .extracting(
                        OperationTaskRepository.OperationTaskRecord::id,
                        OperationTaskRepository.OperationTaskRecord::resourceId)
                .containsExactly(taskId, "41");
        assertThat(repository.isOwnedAndRunning(
                taskId,
                "worker-a",
                availableAt.plusSeconds(1)))
                .isTrue();
        assertThat(repository.isOwnedAndRunning(
                taskId,
                "worker-b",
                availableAt.plusSeconds(1)))
                .isFalse();
        assertThat(repository.succeed(
                taskId,
                "worker-b",
                "DELETING",
                1,
                1L,
                "{\"deleted\":true}",
                availableAt.plusSeconds(1))).isFalse();
        assertThat(repository.succeed(
                taskId,
                "worker-a",
                "COMPLETED",
                1,
                1L,
                "{\"deleted\":true}",
                availableAt.plusSeconds(1))).isTrue();
        assertThat(readStatus(taskId)).isEqualTo("SUCCEEDED");
        assertThat(repository.fail(
                taskId,
                "worker-a",
                "FAILED",
                "storage-delete-failed",
                availableAt.plusSeconds(2))).isFalse();
    }

    /**
     * 验证存储清理进入删除阶段后查询不可取消且取消请求被拒绝。
     */
    @Test
    void exposesDeletingStorageCleanupAsNotCancellable() {
        long taskId = createTask(
                "STORAGE_CLEANUP",
                "RUNNING",
                1,
                "2026-08-21T10:00:00Z",
                null);
        jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET stage = 'DELETING'
                        WHERE id = :taskId
                        """)
                .param("taskId", taskId)
                .update();

        var contribution = service.query(new OperationTaskQuery(
                "STORAGE_CLEANUP",
                null,
                null,
                null,
                20));

        assertThat(contribution.items()).singleElement()
                .satisfies(task -> {
                    assertThat(task.stage()).isEqualTo("DELETING");
                    assertThat(task.cancellable()).isFalse();
                });
        assertThat(service.cancel(
                "STORAGE_CLEANUP",
                taskId,
                7L,
                "停止清理").decision())
                .isEqualTo(CancelDecision.INVALID_STATE);
        assertThat(readStatus(taskId)).isEqualTo("RUNNING");
    }

    /**
     * 验证租约过期后旧 Worker 不能继续确认所有权或写入任务终态。
     */
    @Test
    void rejectsExpiredLeaseOwnershipAndTerminalWrites() {
        Instant availableAt = Instant.parse("2026-08-21T10:00:00Z");
        Instant expiredAt = availableAt.plus(Duration.ofMinutes(5))
                .plusSeconds(1);
        long taskId = repository.create(
                "STORAGE_SCAN",
                "STORAGE_SCAN",
                "41",
                "{}",
                availableAt,
                7L);
        repository.claimNext(
                        "STORAGE_SCAN",
                        "worker-a",
                        availableAt,
                        Duration.ofMinutes(5))
                .orElseThrow();

        assertThat(repository.isOwnedAndRunning(
                taskId,
                "worker-a",
                expiredAt)).isFalse();
        assertThat(repository.succeed(
                taskId,
                "worker-a",
                "COMPLETED",
                1,
                1L,
                "{\"completed\":true}",
                expiredAt)).isFalse();
        assertThat(repository.fail(
                taskId,
                "worker-a",
                "SCANNING",
                "storage-scan-failed",
                expiredAt)).isFalse();
        assertThat(readStatus(taskId)).isEqualTo("RUNNING");
    }

    /**
     * 验证只有当前未过期租约 Worker 可以原子续租。
     */
    @Test
    void renewsOnlyCurrentUnexpiredLease() {
        Instant availableAt = Instant.parse("2026-08-21T10:00:00Z");
        long taskId = repository.create(
                "ARCHIVE_EXPORT",
                "ARCHIVE_BATCH",
                "41",
                "{}",
                availableAt,
                7L);
        repository.claimNext(
                        "ARCHIVE_EXPORT",
                        "worker-a",
                        availableAt,
                        Duration.ofMinutes(5))
                .orElseThrow();

        assertThat(repository.renewLease(
                taskId,
                "worker-b",
                availableAt.plusSeconds(1),
                Duration.ofMinutes(5))).isFalse();
        assertThat(repository.renewLease(
                taskId,
                "worker-a",
                availableAt.plusSeconds(1),
                Duration.ofMinutes(5))).isTrue();
        assertThat(repository.renewLease(
                taskId,
                "worker-a",
                availableAt.plus(Duration.ofMinutes(11)),
                Duration.ofMinutes(5))).isFalse();
    }

    /**
     * 验证归档清理和恢复不可逆阶段在统一任务视图中不可取消。
     */
    @Test
    void exposesArchiveIrreversibleStagesAsNotCancellable() {
        long purgeTaskId = createTask(
                "ARCHIVE_EXPORT",
                "RUNNING",
                1,
                "2026-08-21T10:00:00Z",
                null);
        long restoreTaskId = createTask(
                "ARCHIVE_RESTORE",
                "RUNNING",
                1,
                "2026-08-21T10:01:00Z",
                null);
        jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET stage = CASE
                            WHEN id = :purgeTaskId
                                THEN 'ARCHIVE_PURGE'
                            ELSE 'RESTORING'
                        END
                        WHERE id IN (:purgeTaskId, :restoreTaskId)
                        """)
                .param("purgeTaskId", purgeTaskId)
                .param("restoreTaskId", restoreTaskId)
                .update();

        var contribution = service.query(new OperationTaskQuery(
                null,
                null,
                null,
                null,
                20));

        assertThat(contribution.items())
                .filteredOn(task -> task.id() == purgeTaskId
                        || task.id() == restoreTaskId)
                .allSatisfy(task ->
                        assertThat(task.cancellable()).isFalse());
        assertThat(service.cancel(
                "ARCHIVE_EXPORT",
                purgeTaskId,
                7L,
                "停止归档").decision())
                .isEqualTo(CancelDecision.INVALID_STATE);
        assertThat(service.cancel(
                "ARCHIVE_RESTORE",
                restoreTaskId,
                7L,
                "停止恢复").decision())
                .isEqualTo(CancelDecision.INVALID_STATE);
    }

    /**
     * 创建一条测试运维任务。
     *
     * @param type 任务类型
     * @param status 任务状态
     * @param attemptCount 尝试次数
     * @param createdAt 创建时间
     * @param completedAt 可选完成时间
     * @return 任务主键
     */
    private long createTask(
            String type,
            String status,
            int attemptCount,
            String createdAt,
            String completedAt) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_operation_task (
                            task_type, status, stage, progress_current,
                            progress_total, attempt_count, available_at,
                            completed_at, created_at, updated_at
                        )
                        VALUES (
                            :type, :status, 'PROCESSING', 2, 10,
                            :attemptCount, :createdAt, :completedAt,
                            :createdAt, :createdAt
                        )
                        RETURNING id
                        """)
                .param("type", type)
                .param("status", status)
                .param("attemptCount", attemptCount)
                .param("createdAt", OffsetDateTime.parse(createdAt))
                .param(
                        "completedAt",
                        completedAt == null
                                ? null
                                : OffsetDateTime.parse(completedAt),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .query(Long.class)
                .single();
    }

    /**
     * 创建一条与运维任务关联的活动清理申请。
     *
     * @param taskId 运维任务主键
     * @param cleanupStatus 清理状态
     * @return 清理申请主键
     */
    private long createCleanupForTask(
            long taskId,
            String cleanupStatus) {
        long issueId = jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_issue (status)
                        VALUES ('CLEANUP_REQUESTED')
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_cleanup_request (
                            storage_issue_id, operation_task_id, status
                        )
                        VALUES (:issueId, :taskId, :cleanupStatus)
                        RETURNING id
                        """)
                .param("issueId", issueId)
                .param("taskId", taskId)
                .param("cleanupStatus", cleanupStatus)
                .query(Long.class)
                .single();
    }

    /**
     * 创建一条关联导出任务的归档批次。
     *
     * @param taskId 导出任务主键
     * @param status 批次状态
     * @return 归档批次主键
     */
    private long createArchiveBatchForTask(
            long taskId,
            String status) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_batch (
                            status, operation_task_id
                        )
                        VALUES (:status, :taskId)
                        RETURNING id
                        """)
                .param("status", status)
                .param("taskId", taskId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建一条带完整执行态字段的归档批次。
     *
     * @param taskId 导出任务主键
     * @param status 批次状态
     * @return 归档批次主键
     */
    private long createExecutableArchiveBatchForTask(
            long taskId,
            String status) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_batch (
                            status, operation_task_id,
                            manifest_bucket, manifest_object_key,
                            manifest_hash, approved_by_user_id,
                            approved_at, verified_at,
                            error_summary, completed_at
                        )
                        VALUES (
                            :status, :taskId,
                            'archive-bucket', 'archive/manifest.json',
                            REPEAT('a', 64), 7,
                            '2026-08-21T08:05:00Z',
                            CASE
                                WHEN :status IN ('VERIFIED', 'PURGING')
                                    THEN TIMESTAMPTZ
                                        '2026-08-21T08:10:00Z'
                            END,
                            'stale-error',
                            '2026-08-21T08:15:00Z'
                        )
                        RETURNING id
                        """)
                .param("status", status)
                .param("taskId", taskId)
                .query(Long.class)
                .single();
    }

    /**
     * 读取清理申请与关联问题状态。
     *
     * @param cleanupId 清理申请主键
     * @return 清理与问题状态
     */
    private CleanupState readCleanupState(long cleanupId) {
        return jdbcClient.sql(
                        """
                        SELECT cleanup.status AS cleanup_status,
                               cleanup.error_summary,
                               cleanup.executed_at,
                               issue.status AS issue_status,
                               issue.resolution_note,
                               issue.resolved_at
                        FROM sys_storage_cleanup_request cleanup
                        JOIN sys_storage_issue issue
                          ON issue.id = cleanup.storage_issue_id
                        WHERE cleanup.id = :cleanupId
                        """)
                .param("cleanupId", cleanupId)
                .query((resultSet, rowNumber) -> new CleanupState(
                        resultSet.getString("cleanup_status"),
                        resultSet.getString("error_summary"),
                        resultSet.getObject(
                                "executed_at",
                                OffsetDateTime.class),
                        resultSet.getString("issue_status"),
                        resultSet.getString("resolution_note"),
                        resultSet.getObject(
                                "resolved_at",
                                OffsetDateTime.class)))
                .single();
    }

    /**
     * 设置测试任务的租约和可选取消请求。
     *
     * @param id 任务主键
     * @param leaseUntil 租约截止时间
     * @param cancelRequestedAt 可选取消请求时间
     */
    private void setLease(
            long id,
            Instant leaseUntil,
            Instant cancelRequestedAt) {
        jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET worker_id = 'worker-a',
                            claimed_at = :leaseUntil - INTERVAL '1 minute',
                            lease_until = :leaseUntil,
                            cancel_requested_at = :cancelRequestedAt,
                            cancelled_by_user_id = CASE
                                WHEN CAST(:cancelRequestedAt AS TIMESTAMPTZ)
                                    IS NULL THEN NULL
                                ELSE 7
                            END,
                            cancel_reason = CASE
                                WHEN CAST(:cancelRequestedAt AS TIMESTAMPTZ)
                                    IS NULL THEN NULL
                                ELSE '停止过期任务'
                            END
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("leaseUntil", leaseUntil.atOffset(ZoneOffset.UTC))
                .param(
                        "cancelRequestedAt",
                        cancelRequestedAt == null
                                ? null
                                : cancelRequestedAt.atOffset(ZoneOffset.UTC),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
    }

    /**
     * 读取一条任务状态。
     *
     * @param id 任务主键
     * @return 任务状态
     */
    private String readStatus(long id) {
        return jdbcClient.sql(
                        "SELECT status FROM sys_operation_task WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single();
    }

    /**
     * 读取归档批次失败状态。
     *
     * @param batchId 归档批次主键
     * @return 批次状态
     */
    private ArchiveBatchState readArchiveBatchState(long batchId) {
        return jdbcClient.sql(
                        """
                        SELECT status, error_summary, completed_at
                        FROM sys_archive_batch
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .query((resultSet, rowNumber) -> new ArchiveBatchState(
                        resultSet.getString("status"),
                        resultSet.getString("error_summary"),
                        resultSet.getObject(
                                "completed_at",
                                OffsetDateTime.class)))
                .single();
    }

    /**
     * 读取归档批次取消后的收敛状态。
     *
     * @param batchId 归档批次主键
     * @return 批次收敛状态
     */
    private ArchiveBatchResetState readArchiveBatchResetState(long batchId) {
        return jdbcClient.sql(
                        """
                        SELECT status, operation_task_id,
                               manifest_bucket, manifest_object_key,
                               manifest_hash, approved_by_user_id,
                               approved_at, verified_at,
                               error_summary, completed_at
                        FROM sys_archive_batch
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .query((resultSet, rowNumber) -> new ArchiveBatchResetState(
                        resultSet.getString("status"),
                        resultSet.getObject(
                                "operation_task_id",
                                Long.class),
                        resultSet.getString("manifest_bucket"),
                        resultSet.getString("manifest_object_key"),
                        resultSet.getString("manifest_hash"),
                        resultSet.getObject(
                                "approved_by_user_id",
                                Long.class),
                        resultSet.getObject(
                                "approved_at",
                                OffsetDateTime.class),
                        resultSet.getObject(
                                "verified_at",
                                OffsetDateTime.class),
                        resultSet.getString("error_summary"),
                        resultSet.getObject(
                                "completed_at",
                                OffsetDateTime.class)))
                .single();
    }

    private record CleanupState(
            String cleanupStatus,
            String errorSummary,
            OffsetDateTime executedAt,
            String issueStatus,
            String resolutionNote,
            OffsetDateTime resolvedAt) {
    }

    private record ArchiveBatchState(
            String status,
            String errorSummary,
            OffsetDateTime completedAt) {
    }

    private record ArchiveBatchResetState(
            String status,
            Long operationTaskId,
            String manifestBucket,
            String manifestObjectKey,
            String manifestHash,
            Long approvedByUserId,
            OffsetDateTime approvedAt,
            OffsetDateTime verifiedAt,
            String errorSummary,
            OffsetDateTime completedAt) {
    }
}
