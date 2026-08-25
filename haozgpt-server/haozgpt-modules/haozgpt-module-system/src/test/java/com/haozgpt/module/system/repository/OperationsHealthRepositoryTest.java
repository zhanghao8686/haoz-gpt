package com.haozgpt.module.system.repository;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class OperationsHealthRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private OperationsHealthRepository repository;

    /**
     * 每个测试前重建健康摘要依赖的最小真实表结构。
     */
    @BeforeEach
    void resetDatabase() {
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql("DROP TABLE IF EXISTS flyway_schema_history").update();
        jdbcClient.sql("DROP TABLE IF EXISTS sys_storage_scan").update();
        jdbcClient.sql(
                        """
                        CREATE TABLE flyway_schema_history (
                            installed_rank INTEGER PRIMARY KEY,
                            version VARCHAR(50),
                            success BOOLEAN NOT NULL
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_storage_scan (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            total_size BIGINT NOT NULL,
                            snapshot_at TIMESTAMPTZ
                        )
                        """)
                .update();
        repository = new OperationsHealthRepository(jdbcClient);
    }

    /**
     * 验证 Flyway 失败可见，容量取最近完成的存储快照。
     */
    @Test
    void reportsFlywayStatusAndLatestStorageCapacity() {
        jdbcClient.sql(
                        """
                        INSERT INTO flyway_schema_history (
                            installed_rank, version, success
                        )
                        VALUES (1, '15', TRUE), (2, '16', FALSE)
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_storage_scan (total_size, snapshot_at)
                        VALUES
                            (1024, '2026-08-20T08:00:00Z'),
                            (4096, '2026-08-21T08:00:00Z'),
                            (8192, NULL)
                        """)
                .update();

        assertThat(repository.flywayHealth())
                .isEqualTo(new OperationsHealthRepository.FlywayHealth(
                        "FAILED",
                        "15"));
        assertThat(repository.storageCapacity())
                .isEqualTo(new OperationsHealthRepository.StorageCapacity(
                        "AVAILABLE",
                        4096L,
                        null));
    }

    /**
     * 验证没有迁移或存储快照时返回明确未知和不可用状态。
     */
    @Test
    void reportsUnknownHealthWithoutFacts() {
        assertThat(repository.flywayHealth())
                .isEqualTo(new OperationsHealthRepository.FlywayHealth(
                        "UNKNOWN",
                        null));
        assertThat(repository.storageCapacity())
                .isEqualTo(new OperationsHealthRepository.StorageCapacity(
                        "UNAVAILABLE",
                        null,
                        null));
    }
}
