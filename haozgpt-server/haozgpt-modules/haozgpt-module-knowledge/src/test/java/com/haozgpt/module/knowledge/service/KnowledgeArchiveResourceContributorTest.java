package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchiveSelection;
import com.haozgpt.module.system.api.ArchiveResourceContributor.PurgeResult;
import com.haozgpt.module.system.api.ArchiveResourceContributor.RestoreResult;
import java.time.Instant;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class KnowledgeArchiveResourceContributorTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private KnowledgeArchiveResourceContributor contributor;

    /**
     * 每项测试前重建知识任务最小真实表。
     */
    @BeforeEach
    void resetDatabase() {
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql("DROP TABLE IF EXISTS knowledge_job").update();
        jdbcClient.sql(
                        """
                        CREATE TABLE knowledge_job (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            document_id BIGINT NOT NULL,
                            status VARCHAR(16) NOT NULL,
                            stage VARCHAR(32) NOT NULL,
                            updated_at TIMESTAMPTZ NOT NULL
                        )
                        """)
                .update();
        contributor = new KnowledgeArchiveResourceContributor(jdbcClient);
    }

    /**
     * 验证知识任务只导出历史终态记录并支持恢复冲突保护。
     */
    @Test
    void archivesOnlyHistoricalTerminalKnowledgeJobs() {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_job (
                            id, document_id, status, stage, updated_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES
                            (31, 7, 'SUCCEEDED', 'COMPLETED',
                             '2026-07-01T00:00:00Z'),
                            (32, 7, 'RUNNING', 'INDEXING',
                             '2026-07-01T00:00:00Z'),
                            (33, 7, 'FAILED', 'INDEXING',
                             '2026-08-15T00:00:00Z')
                        """)
                .update();

        var exported = contributor.export(new ArchiveSelection(
                "KNOWLEDGE_JOB",
                Instant.parse("2026-08-01T00:00:00Z"),
                100));

        assertThat(exported).singleElement()
                .satisfies(payload -> {
                    assertThat(payload.resourceId()).isEqualTo("31");
                    assertThat(payload.restoreOrder()).isEqualTo(60);
                });
        var payload = exported.getFirst();
        assertThat(contributor.purge(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(PurgeResult.PURGED);
        assertThat(contributor.restore(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(RestoreResult.RESTORED);
        assertThat(contributor.restore(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(RestoreResult.IDEMPOTENT);

        jdbcClient.sql(
                        """
                        UPDATE knowledge_job
                        SET stage = 'INDEXING'
                        WHERE id = 31
                        """)
                .update();
        assertThat(contributor.restore(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(RestoreResult.CONFLICT);
        assertThat(jdbcClient.sql(
                        "SELECT stage FROM knowledge_job WHERE id = 31")
                .query(String.class)
                .single()).isEqualTo("INDEXING");
    }
}
