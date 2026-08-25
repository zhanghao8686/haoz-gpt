package com.haozgpt.module.agent.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ChannelReplyDeliveryRepository {

    private static final int MAX_ATTEMPTS = 3;

    private final JdbcClient jdbcClient;

    /**
     * 创建官方回复任务仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public ChannelReplyDeliveryRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 创建等待 Agent 最终消息的官方回复任务。
     *
     * @param channelId 渠道主键
     * @param conversationId 会话主键
     * @param runId 运行主键
     * @param encryptedDeliveryContext 加密事件级回复路由
     */
    public void createWaiting(
            long channelId,
            long conversationId,
            long runId,
            String encryptedDeliveryContext) {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_channel_reply_delivery (
                            channel_id, conversation_id, run_id,
                            encrypted_delivery_context
                        )
                        VALUES (
                            :channelId, :conversationId, :runId,
                            :encryptedDeliveryContext
                        )
                        ON CONFLICT (run_id) DO NOTHING
                        """)
                .param("channelId", channelId)
                .param("conversationId", conversationId)
                .param("runId", runId)
                .param(
                        "encryptedDeliveryContext",
                        encryptedDeliveryContext)
                .update();
    }

    /**
     * 在助手消息落库事务中激活官方回复任务。
     *
     * @param runId 运行主键
     * @param messageId 助手消息主键
     */
    public void activate(long runId, long messageId) {
        jdbcClient.sql(
                        """
                        UPDATE agent_channel_reply_delivery
                        SET message_id = :messageId,
                            status = 'PENDING',
                            available_at = CURRENT_TIMESTAMP,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE run_id = :runId
                          AND status = 'WAITING_RESULT'
                          AND message_id IS NULL
                        """)
                .param("runId", runId)
                .param("messageId", messageId)
                .update();
    }

    /**
     * 以数据库行锁领取一条待发送或租约过期的官方回复任务。
     *
     * @param workerId 工作线程标识
     * @param now 当前时间
     * @param leaseDuration 租约时长
     * @return 已领取任务
     */
    @Transactional
    public Optional<DeliveryTask> claimNext(
            String workerId,
            Instant now,
            Duration leaseDuration) {
        OffsetDateTime claimedAt = now.atOffset(ZoneOffset.UTC);
        expireExhausted(claimedAt);
        return jdbcClient.sql(
                        """
                        WITH candidate AS (
                            SELECT id
                            FROM agent_channel_reply_delivery
                            WHERE attempt_count < :maxAttempts
                              AND available_at <= :now
                              AND (
                                  status = 'PENDING'
                                  OR (
                                      status = 'RUNNING'
                                      AND lease_until < :now
                                  )
                              )
                            ORDER BY available_at, id
                            FOR UPDATE SKIP LOCKED
                            LIMIT 1
                        ),
                        claimed AS (
                            UPDATE agent_channel_reply_delivery delivery
                            SET status = 'RUNNING',
                                attempt_count =
                                    delivery.attempt_count + 1,
                                claimed_at = :now,
                                lease_until = :leaseUntil,
                                worker_id = :workerId,
                                error_summary = NULL,
                                updated_at = :now
                            FROM candidate
                            WHERE delivery.id = candidate.id
                            RETURNING delivery.*
                        )
                        SELECT claimed.*,
                               channel.channel_type,
                               channel.config_schema_version,
                               channel.config_json::text AS config_json,
                               channel.encrypted_secret,
                               channel.status AS channel_status,
                               message.content
                        FROM claimed
                        JOIN agent_channel channel
                          ON channel.id = claimed.channel_id
                        JOIN agent_message message
                          ON message.id = claimed.message_id
                        """)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", claimedAt)
                .param("leaseUntil", claimedAt.plus(leaseDuration))
                .param("workerId", workerId)
                .query(this::mapTask)
                .optional();
    }

    /**
     * 标记当前租约拥有者已经成功发送回复。
     *
     * @param task 已领取任务
     * @param httpStatus HTTP 状态码
     * @param deliveredAt 成功时间
     * @return 是否成功完成状态转换
     */
    public boolean succeed(
            DeliveryTask task,
            int httpStatus,
            Instant deliveredAt) {
        OffsetDateTime completedAt =
                deliveredAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE agent_channel_reply_delivery
                        SET status = 'SUCCEEDED',
                            http_status = :httpStatus,
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            error_summary = NULL,
                            delivered_at = :deliveredAt,
                            updated_at = :deliveredAt
                        WHERE id = :taskId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND lease_until >= :deliveredAt
                        """)
                .param("taskId", task.id())
                .param("workerId", task.workerId())
                .param("attemptCount", task.attemptCount())
                .param("httpStatus", httpStatus)
                .param("deliveredAt", completedAt)
                .update() == 1;
    }

    /**
     * 根据错误是否可重试和尝试次数安排下次执行或进入失败终态。
     *
     * @param task 已领取任务
     * @param httpStatus 可选 HTTP 状态码
     * @param errorSummary 脱敏错误摘要
     * @param failedAt 失败时间
     * @param retryDelay 重试延迟
     * @param retryable 是否允许重试
     * @return 是否成功完成状态转换
     */
    public boolean fail(
            DeliveryTask task,
            Integer httpStatus,
            String errorSummary,
            Instant failedAt,
            Duration retryDelay,
            boolean retryable) {
        OffsetDateTime failureTime =
                failedAt.atOffset(ZoneOffset.UTC);
        boolean exhausted = !retryable
                || task.attemptCount() >= MAX_ATTEMPTS;
        return jdbcClient.sql(
                        """
                        UPDATE agent_channel_reply_delivery
                        SET status = :nextStatus,
                            available_at = :availableAt,
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            http_status = :httpStatus,
                            error_summary = :errorSummary,
                            updated_at = :failedAt
                        WHERE id = :taskId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND lease_until >= :failedAt
                        """)
                .param("nextStatus", exhausted ? "FAILED" : "PENDING")
                .param(
                        "availableAt",
                        exhausted
                                ? failureTime
                                : failureTime.plus(retryDelay))
                .param("httpStatus", httpStatus, Types.INTEGER)
                .param("errorSummary", errorSummary)
                .param("failedAt", failureTime)
                .param("taskId", task.id())
                .param("workerId", task.workerId())
                .param("attemptCount", task.attemptCount())
                .update() == 1;
    }

    /**
     * 将尝试次数耗尽且租约过期的任务转为失败。
     *
     * @param now 当前时间
     */
    private void expireExhausted(OffsetDateTime now) {
        jdbcClient.sql(
                        """
                        UPDATE agent_channel_reply_delivery
                        SET status = 'FAILED',
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            error_summary =
                                '官方渠道回复超过最大尝试次数',
                            updated_at = :now
                        WHERE status = 'RUNNING'
                          AND attempt_count >= :maxAttempts
                          AND lease_until < :now
                        """)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", now)
                .update();
    }

    /**
     * 将查询行转换为官方回复任务。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 官方回复任务
     * @throws SQLException 字段读取失败
     */
    private DeliveryTask mapTask(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new DeliveryTask(
                resultSet.getLong("id"),
                resultSet.getLong("channel_id"),
                resultSet.getLong("conversation_id"),
                resultSet.getLong("run_id"),
                resultSet.getLong("message_id"),
                resultSet.getString("encrypted_delivery_context"),
                resultSet.getInt("attempt_count"),
                resultSet.getString("worker_id"),
                resultSet.getString("channel_type"),
                resultSet.getInt("config_schema_version"),
                resultSet.getString("config_json"),
                resultSet.getString("encrypted_secret"),
                resultSet.getString("channel_status"),
                resultSet.getString("content"));
    }

    /**
     * 已领取的官方回复任务和发送所需只读配置。
     *
     * @param id 任务主键
     * @param channelId 渠道主键
     * @param conversationId 会话主键
     * @param runId 运行主键
     * @param messageId 消息主键
     * @param encryptedDeliveryContext 加密事件级路由
     * @param attemptCount 当前尝试次数
     * @param workerId 工作线程标识
     * @param channelType 渠道类型
     * @param configSchemaVersion 配置结构版本
     * @param configJson 非敏感配置
     * @param encryptedSecret 渠道密钥密文
     * @param channelStatus 渠道状态
     * @param content 助手消息正文
     */
    public record DeliveryTask(
            long id,
            long channelId,
            long conversationId,
            long runId,
            long messageId,
            String encryptedDeliveryContext,
            int attemptCount,
            String workerId,
            String channelType,
            int configSchemaVersion,
            String configJson,
            String encryptedSecret,
            String channelStatus,
            String content) {
    }
}
