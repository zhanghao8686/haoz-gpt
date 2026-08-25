package com.haozgpt.module.system.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageIssueDraft;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class StorageGovernanceRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private DataSource dataSource;
    private OperationTaskRepository taskRepository;
    private StorageGovernanceRepository repository;

    /**
     * 每个测试前重建存储治理最小真实表结构。
     */
    @BeforeEach
    void resetDatabase() {
        dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        DROP TABLE IF EXISTS sys_archive_item,
                            sys_archive_batch, sys_archive_policy,
                            sys_storage_cleanup_request, sys_storage_issue,
                            sys_storage_scan, sys_operation_task
                        """)
                .update();
        createSchema();
        taskRepository = new OperationTaskRepository(jdbcClient);
        repository = new StorageGovernanceRepository(jdbcClient);
    }

    /**
     * 验证扫描汇总、问题状态和服务端分页按筛选条件稳定返回。
     */
    @Test
    void persistsScanIssuesAndPagesByFilters() {
        Instant now = Instant.parse("2026-08-21T12:00:00Z");
        long taskId = createClaimedTask("STORAGE_SCAN", now);
        long scanId = repository.createScan(
                taskId,
                "CONSISTENCY",
                "haozgpt",
                "documents/");

        assertThat(repository.completeScan(
                scanId,
                taskId,
                "worker-a",
                "haozgpt",
                "system/storage-governance/manifests/1/1.jsonl",
                "a".repeat(64),
                2,
                30,
                2,
                1,
                1,
                now,
                List.of(
                        new StorageIssueDraft(
                                "MISSING",
                                "haozgpt",
                                "documents/missing.pdf",
                                null,
                                "KNOWLEDGE",
                                "KNOWLEDGE_DOCUMENT",
                                "9"),
                        new StorageIssueDraft(
                                "ORPHAN",
                                "haozgpt",
                                "documents/orphan.pdf",
                                12L,
                                null,
                                null,
                                null))))
                .isTrue();

        var scans = repository.findScans(0, 20);
        var issues = repository.findIssues(
                "ORPHAN",
                "OPEN",
                0,
                1);

        assertThat(scans.total()).isEqualTo(1);
        assertThat(scans.items().getFirst())
                .extracting(
                        scan -> scan.manifestHash(),
                        scan -> scan.missingCount(),
                        scan -> scan.orphanCount())
                .containsExactly("a".repeat(64), 1L, 1L);
        assertThat(issues.total()).isEqualTo(1);
        assertThat(issues.items().getFirst())
                .extracting(
                        issue -> issue.issueType(),
                        issue -> issue.objectKey(),
                        issue -> issue.objectSize())
                .containsExactly(
                        "ORPHAN",
                        "documents/orphan.pdf",
                        12L);
        assertThat(jdbcClient.sql(
                        """
                        SELECT status, stage, progress_current,
                               progress_total,
                               result_summary ->> 'scanId' AS scan_id,
                               result_summary ->> 'missingCount'
                                   AS missing_count,
                               worker_id, lease_until
                        FROM sys_operation_task
                        WHERE id = :taskId
                        """)
                .param("taskId", taskId)
                .query((resultSet, rowNumber) -> new ScanTaskState(
                        resultSet.getString("status"),
                        resultSet.getString("stage"),
                        resultSet.getLong("progress_current"),
                        resultSet.getLong("progress_total"),
                        resultSet.getString("scan_id"),
                        resultSet.getString("missing_count"),
                        resultSet.getString("worker_id"),
                        resultSet.getObject(
                                "lease_until",
                                java.time.OffsetDateTime.class)))
                .single()).isEqualTo(new ScanTaskState(
                        "SUCCEEDED",
                        "COMPLETED",
                        2L,
                        2L,
                        Long.toString(scanId),
                        "1",
                        null,
                        null));
    }

    /**
     * 验证问题写入失败时扫描汇总、问题和任务终态全部回滚。
     */
    @Test
    void rollsBackScanAndTaskWhenIssuePersistenceFails() {
        Instant now = Instant.parse("2026-08-21T12:00:00Z");
        long taskId = createClaimedTask("STORAGE_SCAN", now);
        long scanId = repository.createScan(
                taskId,
                "CONSISTENCY",
                "haozgpt",
                null);
        TransactionTemplate transaction = new TransactionTemplate(
                new DataSourceTransactionManager(dataSource));

        assertThatThrownBy(() -> transaction.executeWithoutResult(status ->
                repository.completeScan(
                        scanId,
                        taskId,
                        "worker-a",
                        "haozgpt",
                        "system/storage-governance/manifests/1/1.jsonl",
                        "a".repeat(64),
                        1,
                        12,
                        0,
                        0,
                        1,
                        now,
                        List.of(
                                new StorageIssueDraft(
                                        "ORPHAN",
                                        "haozgpt",
                                        "orphan.bin",
                                        12L,
                                        null,
                                        null,
                                        null),
                                new StorageIssueDraft(
                                        "INVALID",
                                        "haozgpt",
                                        "invalid.bin",
                                        1L,
                                        null,
                                        null,
                                        null)))))
                .isInstanceOf(RuntimeException.class);

        assertThat(repository.findScanByTaskId(taskId).orElseThrow()
                .snapshotAt()).isNull();
        assertThat(repository.findIssues(null, null, 0, 20).total())
                .isZero();
        assertThat(jdbcClient.sql(
                        """
                        SELECT status
                        FROM sys_operation_task
                        WHERE id = :taskId
                        """)
                .param("taskId", taskId)
                .query(String.class)
                .single()).isEqualTo("RUNNING");
    }

    /**
     * 验证过期租约不能保存扫描结果或启动对象清理。
     */
    @Test
    void rejectsGovernanceWritesAfterLeaseExpiry() {
        Instant now = Instant.parse("2026-08-21T12:00:00Z");
        Instant expiredAt = now.plus(Duration.ofMinutes(5))
                .plusSeconds(1);
        long scanTaskId = createClaimedTask("STORAGE_SCAN", now);
        long scanId = repository.createScan(
                scanTaskId,
                "SNAPSHOT",
                "haozgpt",
                null);

        assertThat(repository.completeScan(
                scanId,
                scanTaskId,
                "worker-a",
                "haozgpt",
                "system/storage-governance/manifests/1/1.jsonl",
                "a".repeat(64),
                0,
                0,
                0,
                0,
                0,
                expiredAt,
                List.of())).isFalse();

        long cleanupTaskId = createClaimedTask(
                "STORAGE_CLEANUP",
                now);
        long issueId = jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_issue (
                            scan_id, issue_type, bucket, object_key
                        )
                        VALUES (
                            :scanId, 'ORPHAN', 'haozgpt', 'orphan.bin'
                        )
                        RETURNING id
                        """)
                .param("scanId", scanId)
                .query(Long.class)
                .single();
        long cleanupId = jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_cleanup_request (
                            storage_issue_id, status, request_reason,
                            requested_by_user_id, decision_by_user_id,
                            decided_at, retention_until, operation_task_id
                        )
                        VALUES (
                            :issueId, 'WAITING_RETENTION', '清理孤儿对象',
                            7, 7, :now, :now, :operationTaskId
                        )
                        RETURNING id
                        """)
                .param("issueId", issueId)
                .param("now", now.atOffset(java.time.ZoneOffset.UTC))
                .param("operationTaskId", cleanupTaskId)
                .query(Long.class)
                .single();

        assertThat(repository.markCleanupRunning(
                cleanupId,
                cleanupTaskId,
                "worker-a",
                expiredAt)).isFalse();
    }

    /**
     * 验证同一问题的活动清理申请幂等，并可批准或失败后重新申请。
     */
    @Test
    void createsOneActiveCleanupAndAllowsRetryAfterFailure() {
        long issueId = createOpenOrphanIssue();

        var created = repository.createCleanupRequest(
                issueId,
                "清理无引用文件",
                7L).orElseThrow();
        var repeated = repository.createCleanupRequest(
                issueId,
                "重复申请不改写原因",
                8L).orElseThrow();

        assertThat(repeated.id()).isEqualTo(created.id());
        assertThat(repeated.requestReason()).isEqualTo("清理无引用文件");
        jdbcClient.sql(
                        """
                        UPDATE sys_storage_cleanup_request
                        SET status = 'FAILED',
                            error_summary = 'storage-delete-failed'
                        WHERE id = :cleanupId
                        """)
                .param("cleanupId", created.id())
                .update();
        jdbcClient.sql(
                        """
                        UPDATE sys_storage_issue
                        SET status = 'OPEN'
                        WHERE id = :issueId
                        """)
                .param("issueId", issueId)
                .update();
        assertThat(repository.findCleanup(created.id()).orElseThrow()
                .executedAt()).isNull();

        var retried = repository.createCleanupRequest(
                issueId,
                "失败后重试",
                7L).orElseThrow();

        assertThat(retried.id()).isNotEqualTo(created.id());
        assertThat(repository.findCleanups("PENDING", 0, 20).total())
                .isEqualTo(1);
    }

    /**
     * 验证清理失败只允许当前租约 Worker 原子更新任务、申请和问题。
     */
    @Test
    void failsRunningCleanupAtomicallyOnlyForCurrentLease() {
        Instant now = Instant.parse("2026-08-21T12:00:00Z");
        Instant expiredAt = now.plus(Duration.ofMinutes(5))
                .plusSeconds(1);
        long issueId = createOpenOrphanIssue();
        long cleanupTaskId = createClaimedTask(
                "STORAGE_CLEANUP",
                now);
        long cleanupId = createCleanupForTask(
                issueId,
                cleanupTaskId,
                now);
        jdbcClient.sql(
                        """
                        UPDATE sys_storage_issue
                        SET status = 'CLEANUP_REQUESTED'
                        WHERE id = :issueId
                        """)
                .param("issueId", issueId)
                .update();
        assertThat(repository.markCleanupRunning(
                cleanupId,
                cleanupTaskId,
                "worker-a",
                now)).isTrue();

        assertThat(repository.failCleanup(
                cleanupId,
                cleanupTaskId,
                "worker-a",
                "VALIDATING",
                "storage-cleanup-failed",
                expiredAt,
                false)).isFalse();

        assertThat(repository.findCleanup(cleanupId).orElseThrow().status())
                .isEqualTo("RUNNING");
        assertThat(taskStatus(cleanupTaskId)).isEqualTo("RUNNING");
        assertThat(issueStatus(issueId)).isEqualTo("CLEANUP_REQUESTED");

        assertThat(taskRepository.claimNext(
                        "STORAGE_CLEANUP",
                        "worker-b",
                        expiredAt,
                        Duration.ofMinutes(5)))
                .isPresent();
        assertThat(repository.markCleanupRunning(
                cleanupId,
                cleanupTaskId,
                "worker-b",
                expiredAt)).isTrue();
        assertThat(repository.failCleanup(
                cleanupId,
                cleanupTaskId,
                "worker-b",
                "VALIDATING",
                "storage-cleanup-failed",
                expiredAt,
                false)).isTrue();

        assertThat(repository.findCleanup(cleanupId).orElseThrow().status())
                .isEqualTo("FAILED");
        assertThat(taskStatus(cleanupTaskId)).isEqualTo("FAILED");
        assertThat(issueStatus(issueId)).isEqualTo("OPEN");
    }

    /**
     * 验证删除后旧租约不能写终态，过期任务重领后可原子完成全部状态。
     */
    @Test
    void completesReclaimedRunningCleanupAtomically() {
        Instant now = Instant.parse("2026-08-21T12:00:00Z");
        Instant reclaimedAt = now.plus(Duration.ofMinutes(5))
                .plusSeconds(1);
        long issueId = createOpenOrphanIssue();
        long cleanupTaskId = createClaimedTask(
                "STORAGE_CLEANUP",
                now);
        long cleanupId = jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_cleanup_request (
                            storage_issue_id, status, request_reason,
                            requested_by_user_id, decision_by_user_id,
                            decided_at, retention_until, operation_task_id
                        )
                        VALUES (
                            :issueId, 'WAITING_RETENTION', '清理孤儿对象',
                            7, 7, :now, :now, :operationTaskId
                        )
                        RETURNING id
                        """)
                .param("issueId", issueId)
                .param("now", now.atOffset(java.time.ZoneOffset.UTC))
                .param("operationTaskId", cleanupTaskId)
                .query(Long.class)
                .single();

        assertThat(repository.markCleanupRunning(
                cleanupId,
                cleanupTaskId,
                "worker-a",
                now)).isTrue();
        assertThat(repository.markCleanupDeleting(
                cleanupId,
                cleanupTaskId,
                "worker-a",
                now)).isTrue();
        assertThat(repository.completeCleanup(
                cleanupId,
                cleanupTaskId,
                "worker-a",
                """
                {"cleanupRequestId":1,"deleted":true}
                """,
                reclaimedAt)).isFalse();

        assertThat(taskRepository.claimNext(
                        "STORAGE_CLEANUP",
                        "worker-b",
                        reclaimedAt,
                        Duration.ofMinutes(5)))
                .isPresent();
        assertThat(repository.markCleanupRunning(
                cleanupId,
                cleanupTaskId,
                "worker-b",
                reclaimedAt)).isTrue();
        assertThat(repository.markCleanupDeleting(
                cleanupId,
                cleanupTaskId,
                "worker-b",
                reclaimedAt)).isTrue();
        assertThat(repository.completeCleanup(
                cleanupId,
                cleanupTaskId,
                "worker-b",
                """
                {"cleanupRequestId":1,"deleted":true}
                """,
                reclaimedAt)).isTrue();

        assertThat(repository.findCleanup(cleanupId).orElseThrow().status())
                .isEqualTo("SUCCEEDED");
        assertThat(repository.findCleanup(cleanupId).orElseThrow()
                .executedAt()).isEqualTo(
                        reclaimedAt.atOffset(java.time.ZoneOffset.UTC));
        assertThat(jdbcClient.sql(
                        """
                        SELECT status
                        FROM sys_storage_issue
                        WHERE id = :issueId
                        """)
                .param("issueId", issueId)
                .query(String.class)
                .single()).isEqualTo("RESOLVED");
        assertThat(jdbcClient.sql(
                        """
                        SELECT status
                        FROM sys_operation_task
                        WHERE id = :taskId
                        """)
                .param("taskId", cleanupTaskId)
                .query(String.class)
                .single()).isEqualTo("SUCCEEDED");
        assertThat(jdbcClient.sql(
                        """
                        SELECT result_summary ->> 'deleted'
                        FROM sys_operation_task
                        WHERE id = :taskId
                        """)
                .param("taskId", cleanupTaskId)
                .query(String.class)
                .single()).isEqualTo("true");
        assertThat(jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM sys_operation_task
                        WHERE id = :taskId
                          AND stage = 'COMPLETED'
                          AND progress_current = 1
                          AND progress_total = 1
                          AND worker_id IS NULL
                          AND lease_until IS NULL
                        """)
                .param("taskId", cleanupTaskId)
                .query(Long.class)
                .single()).isEqualTo(1L);
    }

    /**
     * 验证取消和不可逆删除栅栏只能有一个成功进入。
     */
    @Test
    void makesCancellationAndDeletionFenceMutuallyExclusive() {
        Instant now = Instant.parse("2026-08-21T12:00:00Z");
        long fencedTaskId = createClaimedTask("STORAGE_CLEANUP", now);
        long fencedCleanupId = createCleanupForTask(
                createOpenOrphanIssue(),
                fencedTaskId,
                now);

        assertThat(repository.markCleanupRunning(
                fencedCleanupId,
                fencedTaskId,
                "worker-a",
                now)).isTrue();
        assertThat(repository.markCleanupDeleting(
                fencedCleanupId,
                fencedTaskId,
                "worker-a",
                now)).isTrue();
        assertThat(taskRepository.cancel(
                "STORAGE_CLEANUP",
                fencedTaskId,
                7L,
                "停止清理")).isFalse();

        long cancelledTaskId = createClaimedTask("STORAGE_CLEANUP", now);
        long cancelledCleanupId = createCleanupForTask(
                createOpenOrphanIssue(),
                cancelledTaskId,
                now);

        assertThat(taskRepository.cancel(
                "STORAGE_CLEANUP",
                cancelledTaskId,
                7L,
                "停止清理")).isTrue();
        assertThat(repository.markCleanupDeleting(
                cancelledCleanupId,
                cancelledTaskId,
                "worker-a",
                now)).isFalse();
    }

    /**
     * 验证 System 只贡献已完成扫描清单、归档批次清单和归档项对象。
     */
    @Test
    void findsCurrentSystemOwnedStorageReferences() {
        jdbcClient.sql(
                        """
                        INSERT INTO sys_operation_task (
                            task_type, status, request_json,
                            created_by_user_id, completed_at
                        )
                        VALUES (
                            'STORAGE_SCAN', 'SUCCEEDED', '{}'::JSONB,
                            7, CURRENT_TIMESTAMP
                        ),
                        (
                            'STORAGE_SCAN', 'FAILED', '{}'::JSONB,
                            7, CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_scan (
                            operation_task_id, scan_type, bucket,
                            manifest_bucket, manifest_object_key,
                            manifest_hash, snapshot_at
                        )
                        VALUES (
                            1, 'SNAPSHOT', 'haozgpt', 'haozgpt',
                            'system/manifests/completed.jsonl',
                            :hash, CURRENT_TIMESTAMP
                        ),
                        (
                            2, 'SNAPSHOT', 'haozgpt', 'haozgpt',
                            'system/manifests/failed.jsonl',
                            :hash, CURRENT_TIMESTAMP
                        )
                        """)
                .param("hash", "b".repeat(64))
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_policy (
                            name, resource_type, retention_days,
                            archive_bucket, archive_prefix,
                            created_by_user_id
                        )
                        VALUES (
                            '运行归档', 'AGENT_RUN', 30,
                            'haozgpt', 'archives/runs/', 7
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_batch (
                            policy_id, status, manifest_bucket,
                            manifest_object_key, manifest_hash,
                            created_by_user_id, approved_at, verified_at
                        )
                        VALUES (
                            1, 'VERIFIED', 'haozgpt',
                            'archives/runs/manifest.jsonl',
                            :hash, 7, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
                        )
                        """)
                .param("hash", "c".repeat(64))
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_item (
                            batch_id, resource_type, resource_id,
                            archive_object_key, payload_hash, payload_size
                        )
                        VALUES (
                            1, 'AGENT_RUN', '88',
                            'archives/runs/88.json',
                            :hash, 42
                        )
                        """)
                .param("hash", "d".repeat(64))
                .update();

        assertThat(repository.findSystemStorageReferences())
                .extracting(
                        reference -> reference.resourceType(),
                        reference -> reference.objectKey(),
                        reference -> reference.size())
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                "STORAGE_SCAN_MANIFEST",
                                "system/manifests/completed.jsonl",
                                null),
                        org.assertj.core.groups.Tuple.tuple(
                                "ARCHIVE_BATCH_MANIFEST",
                                "archives/runs/manifest.jsonl",
                                null),
                        org.assertj.core.groups.Tuple.tuple(
                                "ARCHIVE_ITEM_OBJECT",
                                "archives/runs/88.json",
                                42L));
    }

    /**
     * 查询运维任务当前状态。
     *
     * @param taskId 任务主键
     * @return 任务状态
     */
    private String taskStatus(long taskId) {
        return jdbcClient.sql(
                        """
                        SELECT status
                        FROM sys_operation_task
                        WHERE id = :taskId
                        """)
                .param("taskId", taskId)
                .query(String.class)
                .single();
    }

    /**
     * 查询存储问题当前状态。
     *
     * @param issueId 问题主键
     * @return 问题状态
     */
    private String issueStatus(long issueId) {
        return jdbcClient.sql(
                        """
                        SELECT status
                        FROM sys_storage_issue
                        WHERE id = :issueId
                        """)
                .param("issueId", issueId)
                .query(String.class)
                .single();
    }

    /**
     * 创建并领取一条测试运维任务。
     *
     * @param taskType 任务类型
     * @param now 当前时间
     * @return 任务主键
     */
    private long createClaimedTask(String taskType, Instant now) {
        long taskId = taskRepository.create(
                taskType,
                "STORAGE_SCAN",
                "pending",
                "{}",
                now,
                7L);
        taskRepository.claimNext(
                        taskType,
                        "worker-a",
                        now,
                        Duration.ofMinutes(5))
                .orElseThrow();
        return taskId;
    }

    /**
     * 创建一条用于清理申请的开放孤儿问题。
     *
     * @return 问题主键
     */
    private long createOpenOrphanIssue() {
        Instant now = Instant.parse("2026-08-21T12:00:00Z");
        long taskId = createClaimedTask("STORAGE_SCAN", now);
        long scanId = repository.createScan(
                taskId,
                "CONSISTENCY",
                "haozgpt",
                null);
        repository.completeScan(
                scanId,
                taskId,
                "worker-a",
                "haozgpt",
                "system/storage-governance/manifests/1/1.jsonl",
                "e".repeat(64),
                1,
                12,
                0,
                0,
                1,
                now,
                List.of(new StorageIssueDraft(
                        "ORPHAN",
                        "haozgpt",
                        "orphan.bin",
                        12L,
                        null,
                        null,
                        null)));
        return repository.findIssues("ORPHAN", "OPEN", 0, 20)
                .items()
                .getFirst()
                .id();
    }

    /**
     * 为指定任务创建一条已到保留期的清理申请。
     *
     * @param issueId 孤儿问题主键
     * @param operationTaskId 运维任务主键
     * @param now 当前时间
     * @return 清理申请主键
     */
    private long createCleanupForTask(
            long issueId,
            long operationTaskId,
            Instant now) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_cleanup_request (
                            storage_issue_id, status, request_reason,
                            requested_by_user_id, decision_by_user_id,
                            decided_at, retention_until, operation_task_id
                        )
                        VALUES (
                            :issueId, 'WAITING_RETENTION', '清理孤儿对象',
                            7, 7, :now, :now, :operationTaskId
                        )
                        RETURNING id
                        """)
                .param("issueId", issueId)
                .param("now", now.atOffset(java.time.ZoneOffset.UTC))
                .param("operationTaskId", operationTaskId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建仓储测试需要的 V15 表子集。
     */
    private void createSchema() {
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
                            created_by_user_id BIGINT NOT NULL,
                            started_at TIMESTAMPTZ,
                            completed_at TIMESTAMPTZ,
                            created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_storage_scan (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            operation_task_id BIGINT NOT NULL UNIQUE,
                            scan_type VARCHAR(20) NOT NULL,
                            storage_type VARCHAR(16) NOT NULL DEFAULT 'MINIO',
                            bucket VARCHAR(128),
                            object_prefix VARCHAR(512),
                            manifest_bucket VARCHAR(128),
                            manifest_object_key VARCHAR(512),
                            manifest_hash CHAR(64),
                            object_count BIGINT NOT NULL DEFAULT 0,
                            total_size BIGINT NOT NULL DEFAULT 0,
                            reference_count BIGINT NOT NULL DEFAULT 0,
                            missing_count BIGINT NOT NULL DEFAULT 0,
                            orphan_count BIGINT NOT NULL DEFAULT 0,
                            snapshot_at TIMESTAMPTZ,
                            created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_storage_issue (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            scan_id BIGINT NOT NULL,
                            issue_type VARCHAR(16) NOT NULL,
                            storage_type VARCHAR(16) NOT NULL DEFAULT 'MINIO',
                            bucket VARCHAR(128) NOT NULL,
                            object_key VARCHAR(512) NOT NULL,
                            object_size BIGINT,
                            resource_module VARCHAR(16),
                            resource_type VARCHAR(64),
                            resource_id VARCHAR(128),
                            status VARCHAR(24) NOT NULL DEFAULT 'OPEN',
                            resolution_note TEXT,
                            resolved_by_user_id BIGINT,
                            resolved_at TIMESTAMPTZ,
                            created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            CONSTRAINT ck_test_storage_issue_type CHECK (
                                issue_type IN ('MISSING', 'ORPHAN')
                            )
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_storage_cleanup_request (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            storage_issue_id BIGINT NOT NULL,
                            status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
                            request_reason VARCHAR(1000) NOT NULL,
                            requested_by_user_id BIGINT NOT NULL,
                            decision_by_user_id BIGINT,
                            decision_note VARCHAR(1000),
                            decided_at TIMESTAMPTZ,
                            retention_until TIMESTAMPTZ,
                            operation_task_id BIGINT,
                            error_summary VARCHAR(512),
                            executed_at TIMESTAMPTZ,
                            created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE UNIQUE INDEX uk_test_storage_cleanup_active
                        ON sys_storage_cleanup_request (storage_issue_id)
                        WHERE status IN (
                            'PENDING', 'APPROVED',
                            'WAITING_RETENTION', 'RUNNING'
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_archive_policy (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            name VARCHAR(100) NOT NULL,
                            resource_type VARCHAR(64) NOT NULL,
                            retention_days INTEGER NOT NULL,
                            execution_mode VARCHAR(16) NOT NULL DEFAULT 'MANUAL',
                            schedule_cron VARCHAR(100),
                            selection_config JSONB NOT NULL DEFAULT '{}'::JSONB,
                            storage_type VARCHAR(16) NOT NULL DEFAULT 'MINIO',
                            archive_bucket VARCHAR(128) NOT NULL,
                            archive_prefix VARCHAR(512) NOT NULL,
                            enabled BOOLEAN NOT NULL DEFAULT FALSE,
                            created_by_user_id BIGINT NOT NULL,
                            created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_archive_batch (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            policy_id BIGINT NOT NULL,
                            status VARCHAR(20) NOT NULL DEFAULT 'PREVIEWED',
                            manifest_bucket VARCHAR(128),
                            manifest_object_key VARCHAR(512),
                            manifest_hash CHAR(64),
                            operation_task_id BIGINT,
                            created_by_user_id BIGINT NOT NULL,
                            approved_by_user_id BIGINT,
                            approved_at TIMESTAMPTZ,
                            verified_at TIMESTAMPTZ,
                            completed_at TIMESTAMPTZ,
                            error_summary VARCHAR(512),
                            created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_archive_item (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            batch_id BIGINT NOT NULL,
                            resource_type VARCHAR(64) NOT NULL,
                            resource_id VARCHAR(128) NOT NULL,
                            restore_order INTEGER NOT NULL DEFAULT 0,
                            archive_object_key VARCHAR(512) NOT NULL,
                            payload_hash CHAR(64) NOT NULL,
                            payload_size BIGINT NOT NULL DEFAULT 0,
                            restore_status VARCHAR(20) NOT NULL DEFAULT 'NOT_REQUESTED',
                            restored_at TIMESTAMPTZ,
                            restore_error_summary VARCHAR(512),
                            created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
    }

    private record ScanTaskState(
            String status,
            String stage,
            long progressCurrent,
            long progressTotal,
            String scanId,
            String missingCount,
            String workerId,
            java.time.OffsetDateTime leaseUntil) {
    }
}
