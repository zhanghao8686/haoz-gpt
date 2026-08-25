package com.haozgpt.module.system.repository;

import static org.assertj.core.api.Assertions.assertThat;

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

class ArchiveRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(
                    "postgres:17-alpine"));
    private static final Instant NOW =
            Instant.parse("2026-08-22T04:00:00Z");

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private ArchiveRepository repository;
    private long policyId;

    /**
     * 每个测试前重建归档仓储需要的最小真实表。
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
                        DROP TABLE IF EXISTS sys_archive_item,
                            sys_archive_batch, sys_archive_policy,
                            sys_operation_task
                        """)
                .update();
        createSchema();
        repository = new ArchiveRepository(jdbcClient);
        policyId = createPolicy();
    }

    /**
     * 验证已校验失败批次可以关联恢复任务。
     */
    @Test
    void linksRestoreTaskForVerifiedFailedBatch() {
        long exportTaskId = createTask(
                "ARCHIVE_EXPORT",
                "FAILED",
                "ARCHIVE_PURGE",
                null,
                null,
                "41");
        long batchId = createBatch(
                "FAILED",
                exportTaskId,
                NOW.minusSeconds(60));
        long restoreTaskId = createTask(
                "ARCHIVE_RESTORE",
                "PENDING",
                null,
                null,
                null,
                Long.toString(batchId));

        assertThat(repository.linkRestoreTask(
                batchId,
                restoreTaskId,
                NOW)).isTrue();
    }

    /**
     * 验证定时策略只能被一个调度轮次领取，停用后不再参与扫描。
     */
    @Test
    void claimsAndDisablesScheduledPolicyAtomically() {
        long scheduledPolicyId = createScheduledPolicy();
        var policy = repository.findEnabledScheduledPolicies(20).stream()
                .filter(item -> item.id() == scheduledPolicyId)
                .findFirst()
                .orElseThrow();

        assertThat(repository.claimScheduledPolicy(
                scheduledPolicyId,
                policy.updatedAt(),
                NOW)).isTrue();
        assertThat(repository.claimScheduledPolicy(
                scheduledPolicyId,
                policy.updatedAt(),
                NOW.plusSeconds(1))).isFalse();
        assertThat(repository.updatePolicyEnabled(
                scheduledPolicyId,
                false,
                NOW.plusSeconds(1))).isTrue();
        assertThat(repository.findEnabledScheduledPolicies(20))
                .noneMatch(item -> item.id() == scheduledPolicyId);
    }

    /**
     * 验证同一批次已有活动恢复任务时拒绝并发覆盖。
     */
    @Test
    void rejectsConcurrentActiveRestoreTask() {
        long exportTaskId = createTask(
                "ARCHIVE_EXPORT",
                "SUCCEEDED",
                "COMPLETED",
                null,
                null,
                "41");
        long batchId = createBatch(
                "SUCCEEDED",
                exportTaskId,
                NOW.minusSeconds(60));
        long firstRestoreTaskId = createTask(
                "ARCHIVE_RESTORE",
                "PENDING",
                null,
                null,
                null,
                Long.toString(batchId));
        long secondRestoreTaskId = createTask(
                "ARCHIVE_RESTORE",
                "PENDING",
                null,
                null,
                null,
                Long.toString(batchId));

        assertThat(repository.linkRestoreTask(
                batchId,
                firstRestoreTaskId,
                NOW)).isTrue();
        assertThat(repository.linkRestoreTask(
                batchId,
                secondRestoreTaskId,
                NOW)).isFalse();

        setTaskStatus(firstRestoreTaskId, "SUCCEEDED");
        assertThat(repository.linkRestoreTask(
                batchId,
                secondRestoreTaskId,
                NOW.plusSeconds(1))).isTrue();
    }

    /**
     * 验证恢复状态写入必须来自已关联且持有租约的根恢复任务。
     */
    @Test
    void requiresLinkedRootRestoreTaskForItemStateWrites() {
        long parentExportTaskId = createTask(
                "ARCHIVE_EXPORT",
                "SUCCEEDED",
                "COMPLETED",
                null,
                null,
                "41");
        long parentBatchId = createBatch(
                "SUCCEEDED",
                parentExportTaskId,
                NOW.minusSeconds(120));
        long parentItemId = createItem(
                parentBatchId,
                "AGENT_RUN",
                "41",
                10);
        long rootExportTaskId = createTask(
                "ARCHIVE_EXPORT",
                "SUCCEEDED",
                "COMPLETED",
                null,
                null,
                "42");
        long rootBatchId = createBatch(
                "SUCCEEDED",
                rootExportTaskId,
                NOW.minusSeconds(60));
        long restoreTaskId = createTask(
                "ARCHIVE_RESTORE",
                "PENDING",
                null,
                null,
                null,
                Long.toString(rootBatchId));

        assertThat(repository.markItemRestoring(
                parentItemId,
                restoreTaskId,
                "worker-a",
                NOW)).isFalse();

        assertThat(repository.linkRestoreTask(
                rootBatchId,
                restoreTaskId,
                NOW)).isTrue();
        claimRestoreTask(restoreTaskId);
        assertThat(repository.markItemRestoring(
                parentItemId,
                restoreTaskId,
                "worker-a",
                NOW)).isTrue();
    }

    /**
     * 验证只选择已结束归档中的最新父资源，跳过仍在清理的批次。
     */
    @Test
    void findsLatestCompletedVerifiedParentItem() {
        long completedTaskId = createTask(
                "ARCHIVE_EXPORT",
                "SUCCEEDED",
                "COMPLETED",
                null,
                null,
                "41");
        long completedBatchId = createBatch(
                "SUCCEEDED",
                completedTaskId,
                NOW.minusSeconds(120));
        long completedItemId = createItem(
                completedBatchId,
                "AGENT_RUN",
                "41",
                10);
        long purgingTaskId = createTask(
                "ARCHIVE_EXPORT",
                "RUNNING",
                "ARCHIVE_PURGE",
                "worker-a",
                NOW.plusSeconds(300),
                "42");
        long purgingBatchId = createBatch(
                "PURGING",
                purgingTaskId,
                NOW.minusSeconds(60));
        createItem(purgingBatchId, "AGENT_RUN", "41", 10);

        assertThat(repository.findLatestVerifiedItem(
                        "AGENT_RUN",
                        "41"))
                .get()
                .extracting(
                        ArchiveRepository.ArchiveItemRecord::id,
                        ArchiveRepository.ArchiveItemRecord::batchId)
                .containsExactly(completedItemId, completedBatchId);
    }

    /**
     * 验证归档写入、校验和清理状态只接受当前未过期租约。
     */
    @Test
    void completesArchiveLifecycleOnlyForCurrentLease() {
        long taskId = createTask(
                "ARCHIVE_EXPORT",
                "RUNNING",
                "EXPORTING",
                "worker-a",
                NOW.plusSeconds(300),
                "41");
        long batchId = createBatch(
                "EXPORTING",
                taskId,
                null);

        assertThat(repository.saveItem(
                batchId,
                taskId,
                "worker-b",
                "AGENT_RUN",
                "41",
                10,
                "archive/41.json",
                "a".repeat(64),
                64,
                NOW)).isFalse();
        assertThat(repository.saveItem(
                batchId,
                taskId,
                "worker-a",
                "AGENT_RUN",
                "41",
                10,
                "archive/41.json",
                "a".repeat(64),
                64,
                NOW)).isTrue();
        assertThat(repository.verifyBatch(
                batchId,
                taskId,
                "worker-a",
                "archive-bucket",
                "archive/manifest.json",
                "b".repeat(64),
                1,
                64,
                NOW)).isTrue();
        setTaskStage(taskId, "ARCHIVE_PURGE");
        assertThat(repository.beginPurge(
                batchId,
                taskId,
                "worker-a",
                NOW)).isTrue();
        assertThat(repository.completeBatch(
                batchId,
                taskId,
                "worker-b",
                NOW)).isFalse();
        assertThat(repository.completeBatch(
                batchId,
                taskId,
                "worker-a",
                NOW)).isTrue();
        assertThat(repository.findBatch(batchId).orElseThrow().status())
                .isEqualTo("SUCCEEDED");
    }

    /**
     * 创建归档仓储最小表结构。
     */
    private void createSchema() {
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_operation_task (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            task_type VARCHAR(32) NOT NULL,
                            resource_type VARCHAR(64),
                            resource_id VARCHAR(128),
                            status VARCHAR(16) NOT NULL,
                            stage VARCHAR(32),
                            worker_id VARCHAR(100),
                            lease_until TIMESTAMPTZ,
                            cancel_requested_at TIMESTAMPTZ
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
                            execution_mode VARCHAR(16) NOT NULL,
                            schedule_cron VARCHAR(100),
                            selection_config JSONB NOT NULL,
                            storage_type VARCHAR(16) NOT NULL,
                            archive_bucket VARCHAR(128) NOT NULL,
                            archive_prefix VARCHAR(512) NOT NULL,
                            enabled BOOLEAN NOT NULL,
                            created_by_user_id BIGINT NOT NULL,
                            created_at TIMESTAMPTZ NOT NULL,
                            updated_at TIMESTAMPTZ NOT NULL
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_archive_batch (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            policy_id BIGINT NOT NULL,
                            status VARCHAR(20) NOT NULL,
                            range_start TIMESTAMPTZ,
                            range_end TIMESTAMPTZ,
                            item_count BIGINT NOT NULL DEFAULT 0,
                            estimated_bytes BIGINT,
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
                            created_at TIMESTAMPTZ NOT NULL,
                            updated_at TIMESTAMPTZ NOT NULL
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
                            restore_order INTEGER NOT NULL,
                            archive_object_key VARCHAR(512) NOT NULL,
                            payload_hash CHAR(64) NOT NULL,
                            payload_size BIGINT NOT NULL,
                            restore_status VARCHAR(20) NOT NULL
                                DEFAULT 'NOT_REQUESTED',
                            restored_at TIMESTAMPTZ,
                            restore_error_summary VARCHAR(512),
                            created_at TIMESTAMPTZ NOT NULL,
                            updated_at TIMESTAMPTZ NOT NULL,
                            UNIQUE (batch_id, resource_type, resource_id)
                        )
                        """)
                .update();
    }

    /**
     * 创建归档策略。
     *
     * @return 策略主键
     */
    private long createPolicy() {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_policy (
                            name, resource_type, retention_days,
                            execution_mode, selection_config, storage_type,
                            archive_bucket, archive_prefix, enabled,
                            created_by_user_id, created_at, updated_at
                        )
                        VALUES (
                            '运行归档', 'AGENT_RUN', 30,
                            'MANUAL', '{}'::JSONB, 'MINIO',
                            'archive-bucket', 'archive', TRUE,
                            7, :now, :now
                        )
                        RETURNING id
                        """)
                .param("now", databaseTime(NOW))
                .query(Long.class)
                .single();
    }

    /**
     * 创建一条到期的启用定时归档策略。
     *
     * @return 策略主键
     */
    private long createScheduledPolicy() {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_policy (
                            name, resource_type, retention_days,
                            execution_mode, schedule_cron,
                            selection_config, storage_type,
                            archive_bucket, archive_prefix, enabled,
                            created_by_user_id, created_at, updated_at
                        )
                        VALUES (
                            '定时运行归档', 'AGENT_RUN', 30,
                            'SCHEDULED', '0 * * * * *',
                            '{}'::JSONB, 'MINIO',
                            'archive-bucket', 'scheduled', TRUE,
                            7, :createdAt, :updatedAt
                        )
                        RETURNING id
                        """)
                .param("createdAt", databaseTime(NOW.minusSeconds(600)))
                .param("updatedAt", databaseTime(NOW.minusSeconds(120)))
                .query(Long.class)
                .single();
    }

    /**
     * 创建运维任务。
     *
     * @param taskType 任务类型
     * @param status 任务状态
     * @param stage 当前阶段
     * @param workerId Worker 标识
     * @param leaseUntil 租约截止时间
     * @param resourceId 关联资源标识
     * @return 任务主键
     */
    private long createTask(
            String taskType,
            String status,
            String stage,
            String workerId,
            Instant leaseUntil,
            String resourceId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_operation_task (
                            task_type, resource_type, resource_id,
                            status, stage, worker_id, lease_until
                        )
                        VALUES (
                            :taskType, 'ARCHIVE_BATCH', :resourceId,
                            :status, :stage, :workerId, :leaseUntil
                        )
                        RETURNING id
                        """)
                .param("taskType", taskType)
                .param("resourceId", resourceId)
                .param("status", status)
                .param("stage", stage, java.sql.Types.VARCHAR)
                .param("workerId", workerId, java.sql.Types.VARCHAR)
                .param(
                        "leaseUntil",
                        leaseUntil == null
                                ? null
                                : databaseTime(leaseUntil),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .query(Long.class)
                .single();
    }

    /**
     * 创建归档批次。
     *
     * @param status 批次状态
     * @param taskId 当前任务主键
     * @param verifiedAt 可选校验时间
     * @return 批次主键
     */
    private long createBatch(
            String status,
            long taskId,
            Instant verifiedAt) {
        boolean verified = verifiedAt != null;
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_batch (
                            policy_id, status, item_count, estimated_bytes,
                            manifest_bucket, manifest_object_key,
                            manifest_hash, operation_task_id,
                            created_by_user_id, approved_by_user_id,
                            approved_at, verified_at, completed_at,
                            created_at, updated_at
                        )
                        VALUES (
                            :policyId, :status, 0, 0,
                            :manifestBucket, :manifestObjectKey,
                            :manifestHash, :taskId,
                            7, 7, :approvedAt, :verifiedAt, :completedAt,
                            :createdAt, :createdAt
                        )
                        RETURNING id
                        """)
                .param("policyId", policyId)
                .param("status", status)
                .param(
                        "manifestBucket",
                        verified ? "archive-bucket" : null,
                        java.sql.Types.VARCHAR)
                .param(
                        "manifestObjectKey",
                        verified ? "archive/manifest.json" : null,
                        java.sql.Types.VARCHAR)
                .param(
                        "manifestHash",
                        verified ? "a".repeat(64) : null,
                        java.sql.Types.CHAR)
                .param("taskId", taskId)
                .param("approvedAt", databaseTime(NOW.minusSeconds(300)))
                .param(
                        "verifiedAt",
                        verified ? databaseTime(verifiedAt) : null,
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "completedAt",
                        status.equals("SUCCEEDED")
                                || status.equals("FAILED")
                                ? databaseTime(NOW.minusSeconds(30))
                                : null,
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("createdAt", databaseTime(NOW.minusSeconds(600)))
                .query(Long.class)
                .single();
    }

    /**
     * 创建归档项。
     *
     * @param batchId 批次主键
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @param restoreOrder 恢复顺序
     * @return 归档项主键
     */
    private long createItem(
            long batchId,
            String resourceType,
            String resourceId,
            int restoreOrder) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_item (
                            batch_id, resource_type, resource_id,
                            restore_order, archive_object_key,
                            payload_hash, payload_size,
                            created_at, updated_at
                        )
                        VALUES (
                            :batchId, :resourceType, :resourceId,
                            :restoreOrder, :objectKey,
                            :payloadHash, 64, :now, :now
                        )
                        RETURNING id
                        """)
                .param("batchId", batchId)
                .param("resourceType", resourceType)
                .param("resourceId", resourceId)
                .param("restoreOrder", restoreOrder)
                .param("objectKey", "archive/" + batchId + "/" + resourceId)
                .param("payloadHash", "b".repeat(64))
                .param("now", databaseTime(NOW))
                .query(Long.class)
                .single();
    }

    /**
     * 更新任务状态。
     *
     * @param taskId 任务主键
     * @param status 新状态
     */
    private void setTaskStatus(long taskId, String status) {
        jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET status = :status
                        WHERE id = :taskId
                        """)
                .param("taskId", taskId)
                .param("status", status)
                .update();
    }

    /**
     * 更新任务阶段。
     *
     * @param taskId 任务主键
     * @param stage 新阶段
     */
    private void setTaskStage(long taskId, String stage) {
        jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET stage = :stage
                        WHERE id = :taskId
                        """)
                .param("taskId", taskId)
                .param("stage", stage)
                .update();
    }

    /**
     * 将已关联恢复任务设置为当前 Worker 持有的运行状态。
     *
     * @param taskId 任务主键
     */
    private void claimRestoreTask(long taskId) {
        jdbcClient.sql(
                        """
                        UPDATE sys_operation_task
                        SET status = 'RUNNING',
                            stage = 'RESTORING',
                            worker_id = 'worker-a',
                            lease_until = :leaseUntil
                        WHERE id = :taskId
                        """)
                .param("taskId", taskId)
                .param(
                        "leaseUntil",
                        databaseTime(NOW.plusSeconds(300)))
                .update();
    }

    /**
     * 将时刻转换为数据库 UTC 时间。
     *
     * @param instant 时刻
     * @return UTC 偏移时间
     */
    private OffsetDateTime databaseTime(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
