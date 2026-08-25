package com.haozgpt.module.system.repository;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class OpenApiUsageRepository {

    private final JdbcClient jdbcClient;
    private final TransactionTemplate transactionTemplate;

    /**
     * 创建生产环境额度仓储。
     *
     * @param jdbcClient JDBC 客户端
     * @param transactionManager 事务管理器
     */
    @Autowired
    public OpenApiUsageRepository(
            JdbcClient jdbcClient,
            PlatformTransactionManager transactionManager) {
        this.jdbcClient = jdbcClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 创建单 SQL 集成测试使用的额度仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public OpenApiUsageRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
        this.transactionTemplate = null;
    }

    /**
     * 原子占用一个分钟或每日额度窗口。
     *
     * @param apiKeyId Key 主键
     * @param windowType 窗口类型
     * @param limit 请求上限
     * @param now 当前时间
     * @return 是否占用成功
     */
    public boolean consume(
            long apiKeyId,
            String windowType,
            int limit,
            OffsetDateTime now) {
        OffsetDateTime windowStart = windowStart(windowType, now);
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_api_usage_window (
                            api_key_id, window_type, window_start,
                            request_count, updated_at
                        )
                        VALUES (
                            :apiKeyId, :windowType, :windowStart,
                            1, CURRENT_TIMESTAMP
                        )
                        ON CONFLICT (api_key_id, window_type, window_start)
                        DO UPDATE
                        SET request_count =
                                sys_api_usage_window.request_count + 1,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE sys_api_usage_window.request_count < :limit
                        RETURNING request_count
                        """)
                .param("apiKeyId", apiKeyId)
                .param("windowType", windowType)
                .param("windowStart", windowStart)
                .param("limit", limit)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    /**
     * 在同一事务中占用分钟和每日额度，任一失败则回滚。
     *
     * @param apiKeyId Key 主键
     * @param minuteLimit 分钟上限
     * @param dailyQuota 每日额度
     * @param now 当前时间
     * @return 是否全部占用成功
     */
    public boolean consumeRequest(
            long apiKeyId,
            Integer minuteLimit,
            Integer dailyQuota,
            OffsetDateTime now) {
        if (transactionTemplate == null) {
            return consumeConfiguredWindows(
                    apiKeyId, minuteLimit, dailyQuota, now);
        }
        Boolean accepted = transactionTemplate.execute(status -> {
            boolean result = consumeConfiguredWindows(
                    apiKeyId, minuteLimit, dailyQuota, now);
            if (!result) {
                status.setRollbackOnly();
            }
            return result;
        });
        return Boolean.TRUE.equals(accepted);
    }

    /**
     * 依次占用已配置额度窗口。
     *
     * @param apiKeyId Key 主键
     * @param minuteLimit 分钟上限
     * @param dailyQuota 每日额度
     * @param now 当前时间
     * @return 是否全部成功
     */
    private boolean consumeConfiguredWindows(
            long apiKeyId,
            Integer minuteLimit,
            Integer dailyQuota,
            OffsetDateTime now) {
        if (minuteLimit != null
                && !consume(apiKeyId, "MINUTE", minuteLimit, now)) {
            return false;
        }
        return dailyQuota == null
                || consume(apiKeyId, "DAY", dailyQuota, now);
    }

    /**
     * 按 UTC 计算额度窗口起点。
     *
     * @param windowType 窗口类型
     * @param now 当前时间
     * @return 窗口起点
     */
    private OffsetDateTime windowStart(
            String windowType,
            OffsetDateTime now) {
        OffsetDateTime utc = now.withOffsetSameInstant(ZoneOffset.UTC);
        return switch (windowType) {
            case "MINUTE" -> utc.withSecond(0).withNano(0);
            case "DAY" -> utc.toLocalDate().atStartOfDay().atOffset(ZoneOffset.UTC);
            default -> throw new IllegalArgumentException("不支持的额度窗口类型");
        };
    }
}
