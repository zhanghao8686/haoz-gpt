package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.storage.core.exception.ObjectStorageErrorCode;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class KnowledgeImportCleanupWorkerTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private ObjectStorage objectStorage;
    private KnowledgeImportCleanupWorker worker;

    /**
     * 每个测试前重建过期清理所需的最小真实表结构。
     */
    @BeforeEach
    void resetDatabase() {
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_import_preview_item").update();
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_import_job").update();
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_import_file").update();
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_import_batch").update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_import_batch (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            status VARCHAR(20) NOT NULL,
                            expires_at TIMESTAMPTZ NOT NULL,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_import_file (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            batch_id BIGINT NOT NULL,
                            bucket VARCHAR(128),
                            object_key VARCHAR(512)
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_import_job (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            batch_id BIGINT NOT NULL
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_import_preview_item (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            batch_id BIGINT NOT NULL
                        )
                        """)
                .update();
        objectStorage = mock(ObjectStorage.class);
        worker = new KnowledgeImportCleanupWorker(
                new KnowledgeImportRepository(jdbcClient),
                objectStorage);
    }

    /**
     * 验证只清理已过期且未确认的批次，保留未来和终态批次。
     */
    @Test
    void cleansOnlyExpiredUnconfirmedBatches() {
        Instant now = Instant.now();
        for (String status : java.util.List.of(
                "DRAFT",
                "CONFIGURED",
                "PREVIEWING",
                "PREVIEW_FAILED",
                "READY")) {
            long batchId = createBatch(status, now.minus(Duration.ofHours(1)));
            createFile(batchId, "expired-" + status);
        }
        long futureBatchId = createBatch(
                "DRAFT",
                now.plus(Duration.ofHours(1)));
        createFile(futureBatchId, "future");
        long confirmedBatchId = createBatch(
                "CONFIRMED",
                now.minus(Duration.ofHours(1)));
        createFile(confirmedBatchId, "confirmed");
        long abandonedBatchId = createBatch(
                "ABANDONED",
                now.minus(Duration.ofHours(1)));
        createFile(abandonedBatchId, "abandoned");
        long alreadyExpiredBatchId = createBatch(
                "EXPIRED",
                now.minus(Duration.ofHours(1)));
        createFile(alreadyExpiredBatchId, "already-expired");

        worker.cleanupExpired();

        for (String status : java.util.List.of(
                "DRAFT",
                "CONFIGURED",
                "PREVIEWING",
                "PREVIEW_FAILED",
                "READY")) {
            verify(objectStorage).delete("knowledge", "expired-" + status);
        }
        verify(objectStorage, never()).delete("knowledge", "future");
        verify(objectStorage, never()).delete("knowledge", "confirmed");
        verify(objectStorage, never()).delete("knowledge", "abandoned");
        verify(objectStorage, never()).delete("knowledge", "already-expired");

        assertThat(countBatchesByStatus("EXPIRED")).isEqualTo(6);
        assertThat(countFiles(futureBatchId)).isEqualTo(1);
        assertThat(countFiles(confirmedBatchId)).isEqualTo(1);
        assertThat(countFiles(abandonedBatchId)).isEqualTo(1);
        assertThat(countFiles(alreadyExpiredBatchId)).isEqualTo(1);
        assertThat(countAllFiles()).isEqualTo(4);
    }

    /**
     * 验证对象删除失败时保留批次、文件、任务和预览数据供后续重试。
     */
    @Test
    void keepsDatabaseRowsWhenObjectDeletionFails() {
        long batchId = createBatch(
                "READY",
                Instant.now().minus(Duration.ofHours(1)));
        createFile(batchId, "delete-fails");
        createJob(batchId);
        createPreviewItem(batchId);
        doThrow(new ObjectStorageException(
                        ObjectStorageErrorCode.UNAVAILABLE,
                        "对象存储暂时不可用"))
                .when(objectStorage)
                .delete("knowledge", "delete-fails");

        worker.cleanupExpired();

        verify(objectStorage).delete("knowledge", "delete-fails");
        assertThat(readBatchStatus(batchId)).isEqualTo("READY");
        assertThat(countFiles(batchId)).isEqualTo(1);
        assertThat(countRows("knowledge_import_job", batchId)).isEqualTo(1);
        assertThat(countRows("knowledge_import_preview_item", batchId)).isEqualTo(1);
    }

    /**
     * 创建导入批次。
     *
     * @param status 批次状态
     * @param expiresAt 过期时间
     * @return 批次主键
     */
    private long createBatch(String status, Instant expiresAt) {
        return jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_batch (status, expires_at)
                        VALUES (:status, :expiresAt)
                        RETURNING id
                        """)
                .param("status", status)
                .param("expiresAt", expiresAt.atOffset(ZoneOffset.UTC))
                .query(Long.class)
                .single();
    }

    /**
     * 创建暂存对象记录。
     *
     * @param batchId 批次主键
     * @param objectKey 对象键
     */
    private void createFile(long batchId, String objectKey) {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_file (batch_id, bucket, object_key)
                        VALUES (:batchId, 'knowledge', :objectKey)
                        """)
                .param("batchId", batchId)
                .param("objectKey", objectKey)
                .update();
    }

    /**
     * 创建导入任务记录。
     *
     * @param batchId 批次主键
     */
    private void createJob(long batchId) {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_job (batch_id)
                        VALUES (:batchId)
                        """)
                .param("batchId", batchId)
                .update();
    }

    /**
     * 创建预览记录。
     *
     * @param batchId 批次主键
     */
    private void createPreviewItem(long batchId) {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_preview_item (batch_id)
                        VALUES (:batchId)
                        """)
                .param("batchId", batchId)
                .update();
    }

    /**
     * 统计指定状态批次数量。
     *
     * @param status 批次状态
     * @return 批次数量
     */
    private long countBatchesByStatus(String status) {
        return jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM knowledge_import_batch
                        WHERE status = :status
                        """)
                .param("status", status)
                .query(Long.class)
                .single();
    }

    /**
     * 统计指定批次的暂存文件数量。
     *
     * @param batchId 批次主键
     * @return 文件数量
     */
    private long countFiles(long batchId) {
        return countRows("knowledge_import_file", batchId);
    }

    /**
     * 统计全部暂存文件数量。
     *
     * @return 文件数量
     */
    private long countAllFiles() {
        return jdbcClient.sql("SELECT COUNT(*) FROM knowledge_import_file")
                .query(Long.class)
                .single();
    }

    /**
     * 读取批次状态。
     *
     * @param batchId 批次主键
     * @return 批次状态
     */
    private String readBatchStatus(long batchId) {
        return jdbcClient.sql(
                        """
                        SELECT status
                        FROM knowledge_import_batch
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .query(String.class)
                .single();
    }

    /**
     * 统计指定表中的批次关联记录。
     *
     * @param tableName 表名
     * @param batchId 批次主键
     * @return 记录数量
     */
    private long countRows(String tableName, long batchId) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM %s WHERE batch_id = :batchId"
                                .formatted(tableName))
                .param("batchId", batchId)
                .query(Long.class)
                .single();
    }
}
