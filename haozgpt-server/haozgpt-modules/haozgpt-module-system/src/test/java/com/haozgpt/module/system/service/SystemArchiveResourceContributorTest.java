package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchiveResourceReference;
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

class SystemArchiveResourceContributorTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private SystemArchiveResourceContributor contributor;

    /**
     * 每项测试前重建两类 System 高增长资源的最小真实表。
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
                        DROP TABLE IF EXISTS sys_open_api_access_log,
                            sys_webhook_delivery
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_open_api_access_log (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            run_id BIGINT,
                            request_id VARCHAR(64) NOT NULL UNIQUE,
                            response_status INTEGER,
                            created_at TIMESTAMPTZ NOT NULL
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_webhook_delivery (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            subscription_id BIGINT NOT NULL,
                            event_id VARCHAR(64) NOT NULL UNIQUE,
                            status VARCHAR(16) NOT NULL,
                            created_at TIMESTAMPTZ NOT NULL,
                            updated_at TIMESTAMPTZ NOT NULL
                        )
                        """)
                .update();
        contributor = new SystemArchiveResourceContributor(jdbcClient);
    }

    /**
     * 验证开放访问日志按截止时间导出，并可安全清理和幂等恢复。
     */
    @Test
    void archivesAndRestoresOpenApiAccessLogs() {
        jdbcClient.sql(
                        """
                        INSERT INTO sys_open_api_access_log (
                            id, run_id, request_id,
                            response_status, created_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES
                            (
                                11, 101, 'request-old', 200,
                                '2026-07-01T00:00:00Z'
                            ),
                            (
                                12, NULL, 'request-new', 201,
                                '2026-08-15T00:00:00Z'
                            )
                        """)
                .update();

        var exported = contributor.export(new ArchiveSelection(
                "OPEN_API_ACCESS_LOG",
                Instant.parse("2026-08-01T00:00:00Z"),
                100));

        assertThat(exported).singleElement()
                .satisfies(payload -> {
                    assertThat(payload.resourceId()).isEqualTo("11");
                    assertThat(payload.restoreOrder()).isEqualTo(40);
                    assertThat(payload.payloadJson())
                            .contains("\"request_id\": \"request-old\"");
                    assertThat(contributor.parentResources(
                            payload.resourceType(),
                            payload.payloadJson())).containsExactly(
                                    new ArchiveResourceReference(
                                            "AGENT_RUN",
                                            "101"));
                });
        var payload = exported.getFirst();
        assertThat(contributor.purge(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(PurgeResult.PURGED);
        assertThat(count("sys_open_api_access_log", 11L)).isZero();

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
        assertThat(count("sys_open_api_access_log", 11L)).isEqualTo(1);
    }

    /**
     * 验证 Webhook 只导出终态记录，且同主键不同内容禁止覆盖。
     */
    @Test
    void rejectsWebhookRestoreWhenPrimaryKeyContentDiffers() {
        jdbcClient.sql(
                        """
                        INSERT INTO sys_webhook_delivery (
                            id, subscription_id, event_id, status,
                            created_at, updated_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES
                            (21, 11, 'event-old', 'SUCCEEDED',
                             '2026-07-01T00:00:00Z',
                             '2026-07-01T00:05:00Z'),
                            (22, 11, 'event-running', 'RUNNING',
                             '2026-07-01T00:00:00Z',
                             '2026-07-01T00:05:00Z')
                        """)
                .update();

        var exported = contributor.export(new ArchiveSelection(
                "WEBHOOK_DELIVERY",
                Instant.parse("2026-08-01T00:00:00Z"),
                100));

        assertThat(exported).singleElement()
                .satisfies(payload -> {
                    assertThat(payload.resourceId()).isEqualTo("21");
                    assertThat(contributor.parentResources(
                            payload.resourceType(),
                            payload.payloadJson())).containsExactly(
                                    new ArchiveResourceReference(
                                            "WEBHOOK_SUBSCRIPTION",
                                            "11"));
                });
        var payload = exported.getFirst();
        assertThat(contributor.purge(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(PurgeResult.PURGED);
        jdbcClient.sql(
                        """
                        INSERT INTO sys_webhook_delivery (
                            id, subscription_id, event_id, status,
                            created_at, updated_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES (
                            21, 11, 'event-conflict', 'FAILED',
                            '2026-07-01T00:00:00Z',
                            '2026-07-01T00:05:00Z'
                        )
                        """)
                .update();

        assertThat(contributor.restore(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(RestoreResult.CONFLICT);
        assertThat(jdbcClient.sql(
                        """
                        SELECT event_id
                        FROM sys_webhook_delivery
                        WHERE id = 21
                        """)
                .query(String.class)
                .single()).isEqualTo("event-conflict");
    }

    /**
     * 查询指定表中目标主键数量。
     *
     * @param tableName 固定测试表名
     * @param id 资源主键
     * @return 记录数量
     */
    private long count(String tableName, long id) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM " + tableName + " WHERE id = :id")
                .param("id", id)
                .query(Long.class)
                .single();
    }
}
