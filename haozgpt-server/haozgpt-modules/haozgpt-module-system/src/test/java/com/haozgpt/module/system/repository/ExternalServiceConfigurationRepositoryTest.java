package com.haozgpt.module.system.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class ExternalServiceConfigurationRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    private static final Instant UPDATED_AT =
            Instant.parse("2026-08-21T08:00:00Z");

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private ExternalServiceConfigurationRepository repository;

    /**
     * 每项测试前重建外部服务配置最小真实表。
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
                        DROP TABLE IF EXISTS sys_external_service_config
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_external_service_config (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            name VARCHAR(100) NOT NULL,
                            service_type VARCHAR(16) NOT NULL,
                            provider_code VARCHAR(64) NOT NULL,
                            base_url VARCHAR(2000) NOT NULL,
                            encrypted_credential TEXT,
                            config_schema_version INTEGER NOT NULL,
                            config_json JSONB NOT NULL,
                            status VARCHAR(16) NOT NULL,
                            test_status VARCHAR(16) NOT NULL,
                            last_tested_at TIMESTAMPTZ,
                            error_summary VARCHAR(512),
                            created_by_user_id BIGINT NOT NULL,
                            created_at TIMESTAMPTZ NOT NULL,
                            updated_at TIMESTAMPTZ NOT NULL
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_external_service_config (
                            id, name, service_type, provider_code, base_url,
                            encrypted_credential, config_schema_version,
                            config_json, status, test_status,
                            created_by_user_id, created_at, updated_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES (
                            41, '文档解析', 'MINERU', 'GENERIC_HTTP',
                            'https://parser.example.com', 'encrypted', 1,
                            '{}'::JSONB, 'DISABLED', 'UNTESTED', 7,
                            :updatedAt, :updatedAt
                        )
                        """)
                .param("updatedAt", UPDATED_AT.atOffset(java.time.ZoneOffset.UTC))
                .update();
        repository = new ExternalServiceConfigurationRepository(jdbcClient);
    }

    /**
     * 验证自检结果仅能写回读取时 updated_at 仍匹配的配置。
     */
    @Test
    void updatesTestResultWithUpdatedAtCompareAndSet() {
        Instant testedAt = Instant.parse("2026-08-22T04:00:00Z");

        assertThat(repository.updateTestResult(
                41L,
                UPDATED_AT.minusSeconds(1),
                "SUCCEEDED",
                testedAt,
                null)).isEmpty();
        assertThat(readTestState()).isEqualTo(new TestState(
                "UNTESTED",
                null,
                null));

        assertThat(repository.updateTestResult(
                41L,
                UPDATED_AT,
                "SUCCEEDED",
                testedAt,
                null)).get()
                .extracting(
                        ExternalServiceConfigurationRepository
                                .ExternalServiceRecord::testStatus,
                        ExternalServiceConfigurationRepository
                                .ExternalServiceRecord::lastTestedAt)
                .containsExactly("SUCCEEDED", testedAt);
    }

    /**
     * 读取自检状态。
     */
    private TestState readTestState() {
        return jdbcClient.sql(
                        """
                        SELECT test_status, last_tested_at, error_summary
                        FROM sys_external_service_config
                        WHERE id = 41
                        """)
                .query((resultSet, rowNumber) -> new TestState(
                        resultSet.getString("test_status"),
                        resultSet.getObject(
                                        "last_tested_at",
                                        OffsetDateTime.class),
                        resultSet.getString("error_summary")))
                .single();
    }

    private record TestState(
            String testStatus,
            OffsetDateTime lastTestedAt,
            String errorSummary) {
    }
}
