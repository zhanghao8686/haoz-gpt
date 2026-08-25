package com.haozgpt.module.system.repository;

import com.haozgpt.module.system.api.OperationsTaskContributor.CancelDecision;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelResult;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTask;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskContribution;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class WebhookRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建 Webhook 仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public WebhookRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 查询平台 Key 是否处于可用状态。
     *
     * @param apiKeyId 平台 Key 主键
     * @return 是否可用
     */
    public boolean apiKeyIsActive(long apiKeyId) {
        return jdbcClient.sql(
                        """
                        SELECT EXISTS (
                            SELECT 1
                            FROM sys_api_key
                            WHERE id = :apiKeyId
                              AND status = 'ACTIVE'
                              AND (
                                  expires_at IS NULL
                                  OR expires_at > CURRENT_TIMESTAMP
                              )
                        )
                        """)
                .param("apiKeyId", apiKeyId)
                .query(Boolean.class)
                .single();
    }

    /**
     * 创建 Webhook 订阅。
     *
     * @param record 待保存订阅
     * @return 已保存订阅
     */
    public WebhookSubscriptionRecord create(
            WebhookSubscriptionRecord record) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_webhook_subscription (
                            api_key_id, name, callback_url, event_types,
                            encrypted_signing_secret, allowed_hosts, status
                        )
                        VALUES (
                            :apiKeyId, :name, :callbackUrl,
                            CAST(:eventTypes AS JSONB),
                            :encryptedSigningSecret,
                            CAST(:allowedHosts AS JSONB), :status
                        )
                        RETURNING id, api_key_id, name, callback_url,
                                  event_types::text,
                                  encrypted_signing_secret,
                                  allowed_hosts::text, status,
                                  created_at, updated_at
                        """)
                .param("apiKeyId", record.apiKeyId())
                .param("name", record.name())
                .param("callbackUrl", record.callbackUrl())
                .param("eventTypes", record.eventTypesJson())
                .param(
                        "encryptedSigningSecret",
                        record.encryptedSigningSecret())
                .param("allowedHosts", record.allowedHostsJson())
                .param("status", record.status())
                .query(this::mapSubscription)
                .single();
    }

    /**
     * 按主键查询 Webhook 订阅。
     *
     * @param subscriptionId 订阅主键
     * @return Webhook 订阅
     */
    public Optional<WebhookSubscriptionRecord> findById(
            long subscriptionId) {
        return jdbcClient.sql(
                        """
                        SELECT id, api_key_id, name, callback_url,
                               event_types::text,
                               encrypted_signing_secret,
                               allowed_hosts::text, status,
                               created_at, updated_at
                        FROM sys_webhook_subscription
                        WHERE id = :subscriptionId
                        """)
                .param("subscriptionId", subscriptionId)
                .query(this::mapSubscription)
                .optional();
    }

    /**
     * 分页查询 Webhook 订阅。
     *
     * @param query 查询条件
     * @return 订阅分页记录
     */
    public WebhookSubscriptionPageRecord findSubscriptionPage(
            WebhookSubscriptionQuery query) {
        int offset = (query.page() - 1) * query.size();
        List<WebhookSubscriptionRecord> items = jdbcClient.sql(
                        """
                        SELECT id, api_key_id, name, callback_url,
                               event_types::text,
                               encrypted_signing_secret,
                               allowed_hosts::text, status,
                               created_at, updated_at
                        FROM sys_webhook_subscription
                        WHERE (
                            CAST(:apiKeyId AS BIGINT) IS NULL
                            OR api_key_id = :apiKeyId
                        )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                          )
                        ORDER BY updated_at DESC, id DESC
                        LIMIT :size OFFSET :offset
                        """)
                .param("apiKeyId", query.apiKeyId(), java.sql.Types.BIGINT)
                .param("status", query.status(), java.sql.Types.VARCHAR)
                .param("size", query.size())
                .param("offset", offset)
                .query(this::mapSubscription)
                .list();
        long total = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM sys_webhook_subscription
                        WHERE (
                            CAST(:apiKeyId AS BIGINT) IS NULL
                            OR api_key_id = :apiKeyId
                        )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                          )
                        """)
                .param("apiKeyId", query.apiKeyId(), java.sql.Types.BIGINT)
                .param("status", query.status(), java.sql.Types.VARCHAR)
                .query(Long.class)
                .single();
        return new WebhookSubscriptionPageRecord(items, total);
    }

    /**
     * 分页查询 Webhook 投递。
     *
     * @param query 查询条件
     * @return 投递分页记录
     */
    public WebhookDeliveryPageRecord findDeliveryPage(
            WebhookDeliveryQuery query) {
        int offset = (query.page() - 1) * query.size();
        List<WebhookDeliveryRecord> items = jdbcClient.sql(
                        """
                        SELECT delivery.id, delivery.subscription_id,
                               delivery.event_id, delivery.event_type,
                               delivery.payload_summary::text,
                               delivery.status, delivery.attempt_count,
                               delivery.available_at,
                               delivery.claimed_at,
                               delivery.lease_until,
                               delivery.worker_id,
                               delivery.http_status,
                               delivery.error_summary,
                               delivery.delivered_at,
                               delivery.created_at,
                               delivery.updated_at
                        FROM sys_webhook_delivery delivery
                        JOIN sys_webhook_subscription subscription
                          ON subscription.id =
                              delivery.subscription_id
                        WHERE (
                            CAST(:apiKeyId AS BIGINT) IS NULL
                            OR subscription.api_key_id = :apiKeyId
                        )
                          AND (
                            CAST(:subscriptionId AS BIGINT) IS NULL
                            OR delivery.subscription_id =
                                :subscriptionId
                          )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR delivery.status = :status
                          )
                        ORDER BY delivery.created_at DESC,
                                 delivery.id DESC
                        LIMIT :size OFFSET :offset
                        """)
                .param("apiKeyId", query.apiKeyId(), java.sql.Types.BIGINT)
                .param(
                        "subscriptionId",
                        query.subscriptionId(),
                        java.sql.Types.BIGINT)
                .param("status", query.status(), java.sql.Types.VARCHAR)
                .param("size", query.size())
                .param("offset", offset)
                .query(this::mapDelivery)
                .list();
        long total = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM sys_webhook_delivery delivery
                        JOIN sys_webhook_subscription subscription
                          ON subscription.id =
                              delivery.subscription_id
                        WHERE (
                            CAST(:apiKeyId AS BIGINT) IS NULL
                            OR subscription.api_key_id = :apiKeyId
                        )
                          AND (
                            CAST(:subscriptionId AS BIGINT) IS NULL
                            OR delivery.subscription_id =
                                :subscriptionId
                          )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR delivery.status = :status
                          )
                        """)
                .param("apiKeyId", query.apiKeyId(), java.sql.Types.BIGINT)
                .param(
                        "subscriptionId",
                        query.subscriptionId(),
                        java.sql.Types.BIGINT)
                .param("status", query.status(), java.sql.Types.VARCHAR)
                .query(Long.class)
                .single();
        return new WebhookDeliveryPageRecord(items, total);
    }

    /**
     * 更新 Webhook 订阅但保留签名密钥密文。
     *
     * @param record 待保存订阅
     * @return 是否更新成功
     */
    public boolean update(WebhookSubscriptionRecord record) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_webhook_subscription
                        SET api_key_id = :apiKeyId,
                            name = :name,
                            callback_url = :callbackUrl,
                            event_types = CAST(:eventTypes AS JSONB),
                            allowed_hosts = CAST(:allowedHosts AS JSONB),
                            status = :status,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :subscriptionId
                        """)
                .param("subscriptionId", record.id())
                .param("apiKeyId", record.apiKeyId())
                .param("name", record.name())
                .param("callbackUrl", record.callbackUrl())
                .param("eventTypes", record.eventTypesJson())
                .param("allowedHosts", record.allowedHostsJson())
                .param("status", record.status())
                .update() == 1;
    }

    /**
     * 删除没有投递历史的 Webhook 订阅。
     *
     * @param subscriptionId 订阅主键
     * @return 是否删除成功
     */
    public boolean delete(long subscriptionId) {
        return jdbcClient.sql(
                        """
                        DELETE FROM sys_webhook_subscription subscription
                        WHERE subscription.id = :subscriptionId
                          AND NOT EXISTS (
                              SELECT 1
                              FROM sys_webhook_delivery delivery
                              WHERE delivery.subscription_id =
                                  subscription.id
                          )
                        """)
                .param("subscriptionId", subscriptionId)
                .update() == 1;
    }

    /**
     * 创建一条等待投递的 Webhook 任务。
     *
     * @param subscriptionId 订阅主键
     * @param eventId 事件标识
     * @param eventType 事件类型
     * @param payloadSummaryJson 可投递负载
     * @return 投递任务
     */
    public WebhookDeliveryRecord createDelivery(
            long subscriptionId,
            String eventId,
            String eventType,
            String payloadSummaryJson) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_webhook_delivery (
                            subscription_id, event_id, event_type,
                            payload_summary
                        )
                        VALUES (
                            :subscriptionId, :eventId, :eventType,
                            CAST(:payloadSummary AS JSONB)
                        )
                        RETURNING id, subscription_id, event_id, event_type,
                                  payload_summary::text, status,
                                  attempt_count, available_at, claimed_at,
                                  lease_until, worker_id, http_status,
                                  error_summary, delivered_at,
                                  created_at, updated_at
                        """)
                .param("subscriptionId", subscriptionId)
                .param("eventId", eventId)
                .param("eventType", eventType)
                .param("payloadSummary", payloadSummaryJson)
                .query(this::mapDelivery)
                .single();
    }

    /**
     * 将失败投递重置为等待状态。
     *
     * @param deliveryId 投递主键
     * @return 已重置投递
     */
    public Optional<WebhookDeliveryRecord> retryDelivery(
            long deliveryId) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_webhook_delivery
                        SET status = 'PENDING',
                            attempt_count = 0,
                            available_at = CURRENT_TIMESTAMP,
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            http_status = NULL,
                            error_summary = NULL,
                            delivered_at = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :deliveryId
                          AND status = 'FAILED'
                        RETURNING id, subscription_id, event_id,
                                  event_type, payload_summary::text,
                                  status, attempt_count, available_at,
                                  claimed_at, lease_until, worker_id,
                                  http_status, error_summary,
                                  delivered_at, created_at, updated_at
                        """)
                .param("deliveryId", deliveryId)
                .query(this::mapDelivery)
                .optional();
    }

    /**
     * 以数据库行锁领取一条待发送或租约过期的 Webhook 任务。
     *
     * @param workerId 工作线程标识
     * @param now 当前时间
     * @param leaseDuration 租约时长
     * @return 已领取任务
     */
    @Transactional
    public Optional<WebhookDeliveryTask> claimNext(
            String workerId,
            Instant now,
            Duration leaseDuration) {
        OffsetDateTime claimedAt = now.atOffset(ZoneOffset.UTC);
        expireExhausted(claimedAt);
        return jdbcClient.sql(
                        """
                        WITH candidate AS (
                            SELECT delivery.id
                            FROM sys_webhook_delivery delivery
                            JOIN sys_webhook_subscription subscription
                              ON subscription.id =
                                  delivery.subscription_id
                            WHERE subscription.status = 'ENABLED'
                              AND delivery.attempt_count < 3
                              AND delivery.available_at <= :now
                              AND (
                                  delivery.status = 'PENDING'
                                  OR (
                                      delivery.status = 'RUNNING'
                                      AND delivery.lease_until < :now
                                  )
                              )
                            ORDER BY delivery.available_at, delivery.id
                            FOR UPDATE OF delivery SKIP LOCKED
                            LIMIT 1
                        ),
                        claimed AS (
                            UPDATE sys_webhook_delivery delivery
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
                        SELECT claimed.id, claimed.subscription_id,
                               claimed.event_id, claimed.event_type,
                               claimed.payload_summary::text,
                               claimed.attempt_count, claimed.worker_id,
                               subscription.callback_url,
                               subscription.encrypted_signing_secret,
                               subscription.allowed_hosts::text,
                               subscription.status AS subscription_status
                        FROM claimed
                        JOIN sys_webhook_subscription subscription
                          ON subscription.id =
                              claimed.subscription_id
                        """)
                .param("now", claimedAt)
                .param("leaseUntil", claimedAt.plus(leaseDuration))
                .param("workerId", workerId)
                .query((resultSet, rowNumber) ->
                        new WebhookDeliveryTask(
                                resultSet.getLong("id"),
                                resultSet.getLong("subscription_id"),
                                resultSet.getString("event_id"),
                                resultSet.getString("event_type"),
                                resultSet.getString("payload_summary"),
                                resultSet.getInt("attempt_count"),
                                resultSet.getString("worker_id"),
                                resultSet.getString("callback_url"),
                                resultSet.getString(
                                        "encrypted_signing_secret"),
                                resultSet.getString("allowed_hosts"),
                                resultSet.getString(
                                        "subscription_status")))
                .optional();
    }

    /**
     * 标记当前租约拥有者已经成功投递 Webhook。
     *
     * @param task 已领取任务
     * @param httpStatus HTTP 状态码
     * @param deliveredAt 成功时间
     * @return 是否完成状态转换
     */
    public boolean succeed(
            WebhookDeliveryTask task,
            int httpStatus,
            Instant deliveredAt) {
        OffsetDateTime completedAt =
                deliveredAt.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE sys_webhook_delivery
                        SET status = 'SUCCEEDED',
                            http_status = :httpStatus,
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            error_summary = NULL,
                            delivered_at = :deliveredAt,
                            updated_at = :deliveredAt
                        WHERE id = :deliveryId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND lease_until >= :deliveredAt
                        """)
                .param("deliveryId", task.id())
                .param("workerId", task.workerId())
                .param("attemptCount", task.attemptCount())
                .param("httpStatus", httpStatus)
                .param("deliveredAt", completedAt)
                .update() == 1;
    }

    /**
     * 按错误是否可重试和尝试次数安排下次执行或失败终态。
     *
     * @param task 已领取任务
     * @param httpStatus 可选 HTTP 状态码
     * @param errorSummary 脱敏错误摘要
     * @param failedAt 失败时间
     * @param retryDelay 重试延迟
     * @param retryable 是否允许重试
     * @return 是否完成状态转换
     */
    public boolean fail(
            WebhookDeliveryTask task,
            Integer httpStatus,
            String errorSummary,
            Instant failedAt,
            Duration retryDelay,
            boolean retryable) {
        OffsetDateTime failureTime =
                failedAt.atOffset(ZoneOffset.UTC);
        boolean exhausted = !retryable || task.attemptCount() >= 3;
        return jdbcClient.sql(
                        """
                        UPDATE sys_webhook_delivery
                        SET status = :nextStatus,
                            available_at = :availableAt,
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            http_status = :httpStatus,
                            error_summary = :errorSummary,
                            updated_at = :failedAt
                        WHERE id = :deliveryId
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
                .param("httpStatus", httpStatus, java.sql.Types.INTEGER)
                .param("errorSummary", errorSummary)
                .param("failedAt", failureTime)
                .param("deliveryId", task.id())
                .param("workerId", task.workerId())
                .param("attemptCount", task.attemptCount())
                .update() == 1;
    }

    /**
     * 将尝试耗尽且租约过期的任务转为失败。
     *
     * @param now 当前时间
     */
    private void expireExhausted(OffsetDateTime now) {
        jdbcClient.sql(
                        """
                        UPDATE sys_webhook_delivery
                        SET status = 'FAILED',
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            error_summary =
                                'Webhook 超过最大尝试次数',
                            updated_at = :now
                        WHERE status = 'RUNNING'
                          AND attempt_count >= 3
                          AND lease_until < :now
                        """)
                .param("now", now)
                .update();
    }

    /**
     * 查询 Webhook 投递对运行总览的任务贡献。
     *
     * @param query 统一任务查询
     * @return Webhook 投递贡献
     */
    public OperationTaskContribution findOperationTasks(
            OperationTaskQuery query) {
        List<OperationTask> items = jdbcClient.sql(
                        """
                        SELECT id, subscription_id, status, attempt_count,
                               claimed_at, delivered_at, created_at,
                               updated_at, error_summary
                        FROM sys_webhook_delivery
                        WHERE (
                            CAST(:from AS TIMESTAMPTZ) IS NULL
                            OR created_at >= :from
                        )
                          AND (
                            CAST(:to AS TIMESTAMPTZ) IS NULL
                            OR created_at < :to
                          )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                          )
                        ORDER BY created_at DESC, id DESC
                        LIMIT :limit
                        """)
                .param(
                        "from",
                        query.from(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "to",
                        query.to(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "status",
                        query.sourceStatus(),
                        java.sql.Types.VARCHAR)
                .param("limit", query.limit())
                .query((resultSet, rowNumber) -> toOperationTask(
                        resultSet.getLong("id"),
                        resultSet.getLong("subscription_id"),
                        resultSet.getString("status"),
                        resultSet.getInt("attempt_count"),
                        resultSet.getObject(
                                "claimed_at",
                                OffsetDateTime.class),
                        resultSet.getObject(
                                "delivered_at",
                                OffsetDateTime.class),
                        resultSet.getObject(
                                "created_at",
                                OffsetDateTime.class),
                        resultSet.getObject(
                                "updated_at",
                                OffsetDateTime.class),
                        resultSet.getString("error_summary")))
                .list();
        long[] counts = jdbcClient.sql(
                        """
                        SELECT COUNT(*) AS total,
                               COUNT(*) FILTER (
                                   WHERE status = 'PENDING'
                               ) AS queued,
                               COUNT(*) FILTER (
                                   WHERE status = 'RUNNING'
                               ) AS running,
                               COUNT(*) FILTER (
                                   WHERE status = 'FAILED'
                               ) AS failed,
                               COUNT(*) FILTER (
                                   WHERE status = 'CANCELLED'
                               ) AS cancelled,
                               COUNT(*) FILTER (
                                   WHERE status = 'SUCCEEDED'
                               ) AS completed
                        FROM sys_webhook_delivery
                        WHERE (
                            CAST(:from AS TIMESTAMPTZ) IS NULL
                            OR created_at >= :from
                        )
                          AND (
                            CAST(:to AS TIMESTAMPTZ) IS NULL
                            OR created_at < :to
                          )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                          )
                        """)
                .param(
                        "from",
                        query.from(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "to",
                        query.to(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "status",
                        query.sourceStatus(),
                        java.sql.Types.VARCHAR)
                .query((resultSet, rowNumber) -> new long[]{
                        resultSet.getLong("total"),
                        resultSet.getLong("queued"),
                        resultSet.getLong("running"),
                        resultSet.getLong("failed"),
                        resultSet.getLong("cancelled"),
                        resultSet.getLong("completed")})
                .single();
        return new OperationTaskContribution(
                items,
                counts[0],
                new TaskStatusCounts(
                        counts[1],
                        counts[2],
                        counts[3],
                        counts[4],
                        counts[5]),
                0L);
    }

    /**
     * 取消尚未开始的 Webhook 投递，运行中投递保持租约所有权。
     *
     * @param deliveryId 投递主键
     * @param administratorId 管理员主键
     * @param reason 取消原因
     * @return 稳定取消结果
     */
    @Transactional
    public CancelResult cancelOperationTask(
            long deliveryId,
            long administratorId,
            String reason) {
        Optional<OperationTask> existing = findOperationTask(deliveryId);
        if (existing.isEmpty()) {
            return new CancelResult(CancelDecision.NOT_FOUND, null);
        }
        OperationTask task = existing.orElseThrow();
        if (task.state() == OperationTaskState.COMPLETED
                || task.state() == OperationTaskState.FAILED
                || task.state() == OperationTaskState.CANCELLED) {
            return new CancelResult(CancelDecision.IDEMPOTENT, task);
        }
        if (!task.cancellable()) {
            return new CancelResult(CancelDecision.INVALID_STATE, task);
        }
        int updated = jdbcClient.sql(
                        """
                        UPDATE sys_webhook_delivery
                        SET status = 'CANCELLED',
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :deliveryId
                          AND status = 'PENDING'
                        """)
                .param("deliveryId", deliveryId)
                .update();
        if (updated == 1) {
            jdbcClient.sql(
                            """
                            INSERT INTO sys_audit_log (
                                operator_user_id, operation, target_type,
                                target_id, result, reason
                            )
                            VALUES (
                                :administratorId,
                                'WEBHOOK_DELIVERY_CANCEL',
                                'WEBHOOK_DELIVERY',
                                :targetId,
                                'SUCCESS',
                                :reason
                            )
                            """)
                    .param("administratorId", administratorId)
                    .param("targetId", Long.toString(deliveryId))
                    .param("reason", reason)
                    .update();
        }
        OperationTask refreshed = findOperationTask(deliveryId)
                .orElse(task);
        if (updated == 1) {
            return new CancelResult(CancelDecision.ACCEPTED, refreshed);
        }
        return refreshed.state() == OperationTaskState.CANCELLED
                || refreshed.state() == OperationTaskState.COMPLETED
                || refreshed.state() == OperationTaskState.FAILED
                ? new CancelResult(CancelDecision.IDEMPOTENT, refreshed)
                : new CancelResult(CancelDecision.INVALID_STATE, refreshed);
    }

    /**
     * 查询一条 Webhook 投递的统一任务详情。
     *
     * @param deliveryId 投递主键
     * @return 统一任务详情
     */
    private Optional<OperationTask> findOperationTask(long deliveryId) {
        return jdbcClient.sql(
                        """
                        SELECT id, subscription_id, status, attempt_count,
                               claimed_at, delivered_at, created_at,
                               updated_at, error_summary
                        FROM sys_webhook_delivery
                        WHERE id = :deliveryId
                        """)
                .param("deliveryId", deliveryId)
                .query((resultSet, rowNumber) -> toOperationTask(
                        resultSet.getLong("id"),
                        resultSet.getLong("subscription_id"),
                        resultSet.getString("status"),
                        resultSet.getInt("attempt_count"),
                        resultSet.getObject(
                                "claimed_at",
                                OffsetDateTime.class),
                        resultSet.getObject(
                                "delivered_at",
                                OffsetDateTime.class),
                        resultSet.getObject(
                                "created_at",
                                OffsetDateTime.class),
                        resultSet.getObject(
                                "updated_at",
                                OffsetDateTime.class),
                        resultSet.getString("error_summary")))
                .optional();
    }

    /**
     * 将 Webhook 投递转换为统一任务详情。
     *
     * @param id 投递主键
     * @param subscriptionId 订阅主键
     * @param status 投递状态
     * @param attemptCount 尝试次数
     * @param claimedAt 领取时间
     * @param deliveredAt 投递完成时间
     * @param createdAt 创建时间
     * @param updatedAt 更新时间
     * @param errorSummary 错误摘要
     * @return 统一任务详情
     */
    private OperationTask toOperationTask(
            long id,
            long subscriptionId,
            String status,
            int attemptCount,
            OffsetDateTime claimedAt,
            OffsetDateTime deliveredAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            String errorSummary) {
        OperationTaskState state = switch (status) {
            case "PENDING" -> OperationTaskState.QUEUED;
            case "RUNNING" -> OperationTaskState.RUNNING;
            case "FAILED" -> OperationTaskState.FAILED;
            case "CANCELLED" -> OperationTaskState.CANCELLED;
            default -> OperationTaskState.COMPLETED;
        };
        String stage = switch (status) {
            case "PENDING" -> "WAITING";
            case "RUNNING" -> "DELIVERING";
            default -> "COMPLETED";
        };
        return new OperationTask(
                "WEBHOOK_DELIVERY",
                id,
                state,
                status,
                stage,
                (long) attemptCount,
                3L,
                "WEBHOOK_SUBSCRIPTION",
                Long.toString(subscriptionId),
                createdAt,
                claimedAt,
                deliveredAt,
                updatedAt,
                errorSummary,
                "PENDING".equals(status));
    }

    /**
     * 映射 Webhook 订阅查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return Webhook 订阅
     * @throws java.sql.SQLException 字段读取失败
     */
    private WebhookSubscriptionRecord mapSubscription(
            java.sql.ResultSet resultSet,
            int rowNumber) throws java.sql.SQLException {
        return new WebhookSubscriptionRecord(
                resultSet.getLong("id"),
                resultSet.getLong("api_key_id"),
                resultSet.getString("name"),
                resultSet.getString("callback_url"),
                resultSet.getString("event_types"),
                resultSet.getString("encrypted_signing_secret"),
                resultSet.getString("allowed_hosts"),
                resultSet.getString("status"),
                resultSet.getObject(
                        "created_at",
                        OffsetDateTime.class),
                resultSet.getObject(
                        "updated_at",
                        OffsetDateTime.class));
    }

    /**
     * 映射 Webhook 投递查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return Webhook 投递
     * @throws java.sql.SQLException 字段读取失败
     */
    private WebhookDeliveryRecord mapDelivery(
            java.sql.ResultSet resultSet,
            int rowNumber) throws java.sql.SQLException {
        return new WebhookDeliveryRecord(
                resultSet.getLong("id"),
                resultSet.getLong("subscription_id"),
                resultSet.getString("event_id"),
                resultSet.getString("event_type"),
                resultSet.getString("payload_summary"),
                resultSet.getString("status"),
                resultSet.getInt("attempt_count"),
                resultSet.getObject(
                        "available_at",
                        OffsetDateTime.class),
                resultSet.getObject(
                        "claimed_at",
                        OffsetDateTime.class),
                resultSet.getObject(
                        "lease_until",
                        OffsetDateTime.class),
                resultSet.getString("worker_id"),
                resultSet.getObject("http_status", Integer.class),
                resultSet.getString("error_summary"),
                resultSet.getObject(
                        "delivered_at",
                        OffsetDateTime.class),
                resultSet.getObject(
                        "created_at",
                        OffsetDateTime.class),
                resultSet.getObject(
                        "updated_at",
                        OffsetDateTime.class));
    }

    public record WebhookSubscriptionRecord(
            Long id,
            long apiKeyId,
            String name,
            String callbackUrl,
            String eventTypesJson,
            String encryptedSigningSecret,
            String allowedHostsJson,
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {

        /**
         * 为服务测试补充数据库生成的主键和时间。
         *
         * @param generatedId 数据库主键
         * @param generatedCreatedAt 创建时间
         * @param generatedUpdatedAt 更新时间
         * @return 带数据库字段的订阅
         */
        public WebhookSubscriptionRecord withIdentity(
                long generatedId,
                OffsetDateTime generatedCreatedAt,
                OffsetDateTime generatedUpdatedAt) {
            return new WebhookSubscriptionRecord(
                    generatedId,
                    apiKeyId,
                    name,
                    callbackUrl,
                    eventTypesJson,
                    encryptedSigningSecret,
                    allowedHostsJson,
                    status,
                    generatedCreatedAt,
                    generatedUpdatedAt);
        }
    }

    public record WebhookDeliveryRecord(
            long id,
            long subscriptionId,
            String eventId,
            String eventType,
            String payloadSummaryJson,
            String status,
            int attemptCount,
            OffsetDateTime availableAt,
            OffsetDateTime claimedAt,
            OffsetDateTime leaseUntil,
            String workerId,
            Integer httpStatus,
            String errorSummary,
            OffsetDateTime deliveredAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record WebhookDeliveryTask(
            long id,
            long subscriptionId,
            String eventId,
            String eventType,
            String payloadSummaryJson,
            int attemptCount,
            String workerId,
            String callbackUrl,
            String encryptedSigningSecret,
            String allowedHostsJson,
            String subscriptionStatus) {
    }

    public record WebhookSubscriptionQuery(
            int page,
            int size,
            Long apiKeyId,
            String status) {
    }

    public record WebhookSubscriptionPageRecord(
            List<WebhookSubscriptionRecord> items,
            long total) {
    }

    public record WebhookDeliveryQuery(
            int page,
            int size,
            Long apiKeyId,
            Long subscriptionId,
            String status) {
    }

    public record WebhookDeliveryPageRecord(
            List<WebhookDeliveryRecord> items,
            long total) {
    }
}
