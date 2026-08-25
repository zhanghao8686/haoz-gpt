package com.haozgpt.module.system.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 读取运行总览所需的系统健康事实。
 */
@Repository
public class OperationsHealthRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建运维健康事实仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public OperationsHealthRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 查询 Flyway 当前状态和最近成功版本。
     *
     * @return Flyway 健康事实
     */
    public FlywayHealth flywayHealth() {
        return jdbcClient.sql(
                        """
                        SELECT
                            CASE
                                WHEN COUNT(*) = 0 THEN 'UNKNOWN'
                                WHEN BOOL_OR(NOT success) THEN 'FAILED'
                                ELSE 'READY'
                            END AS status,
                            (
                                SELECT version
                                FROM flyway_schema_history
                                WHERE success = TRUE
                                  AND version IS NOT NULL
                                ORDER BY installed_rank DESC
                                LIMIT 1
                            ) AS version
                        FROM flyway_schema_history
                        """)
                .query((resultSet, rowNumber) -> new FlywayHealth(
                        resultSet.getString("status"),
                        resultSet.getString("version")))
                .single();
    }

    /**
     * 查询最近一次完成的存储快照容量。
     *
     * @return 存储容量事实
     */
    public StorageCapacity storageCapacity() {
        Long usedBytes = jdbcClient.sql(
                        """
                        SELECT total_size
                        FROM sys_storage_scan
                        WHERE snapshot_at IS NOT NULL
                        ORDER BY snapshot_at DESC, id DESC
                        LIMIT 1
                        """)
                .query(Long.class)
                .optional()
                .orElse(null);
        return usedBytes == null
                ? new StorageCapacity("UNAVAILABLE", null, null)
                : new StorageCapacity("AVAILABLE", usedBytes, null);
    }

    public record FlywayHealth(
            String status,
            String version) {
    }

    public record StorageCapacity(
            String status,
            Long usedBytes,
            Long totalBytes) {
    }
}
