package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.ArchiveResourceContributor;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 显式归档 System 模块的开放访问日志和 Webhook 投递记录。
 */
@Service
public class SystemArchiveResourceContributor
        implements ArchiveResourceContributor {

    private static final Map<String, ArchiveTable> TABLES = Map.of(
            "OPEN_API_ACCESS_LOG",
            new ArchiveTable(
                    "sys_open_api_access_log",
                    "created_at",
                    "TRUE",
                    40),
            "WEBHOOK_DELIVERY",
            new ArchiveTable(
                    "sys_webhook_delivery",
                    "updated_at",
                    "status IN ('SUCCEEDED', 'FAILED', 'CANCELLED')",
                    50));

    private final JdbcClient jdbcClient;

    /**
     * 创建 System 资源归档器。
     *
     * @param jdbcClient JDBC 客户端
     */
    public SystemArchiveResourceContributor(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 返回固定注册的 System 归档资源类型。
     *
     * @return 资源类型集合
     */
    @Override
    public Set<String> supportedResourceTypes() {
        return TABLES.keySet();
    }

    /**
     * 按固定表和终态条件导出归档负载。
     *
     * @param selection 归档选择条件
     * @return 待归档负载
     */
    @Override
    public List<ArchivePayload> export(ArchiveSelection selection) {
        ArchiveTable table = requireTable(selection.resourceType());
        String sql = """
                SELECT resource.id::TEXT AS resource_id,
                       resource.%s AS occurred_at,
                       TO_JSONB(resource)::TEXT AS payload_json
                FROM %s resource
                WHERE resource.%s < :cutoff
                  AND %s
                ORDER BY resource.%s, resource.id
                LIMIT :limit
                """.formatted(
                table.timeColumn(),
                table.tableName(),
                table.timeColumn(),
                table.eligibilitySql(),
                table.timeColumn());
        return jdbcClient.sql(sql)
                .param(
                        "cutoff",
                        selection.cutoff().atOffset(ZoneOffset.UTC))
                .param("limit", selection.limit())
                .query((resultSet, rowNumber) -> new ArchivePayload(
                        selection.resourceType(),
                        resultSet.getString("resource_id"),
                        table.restoreOrder(),
                        resultSet.getObject(
                                        "occurred_at",
                                        OffsetDateTime.class)
                                .toInstant(),
                        resultSet.getString("payload_json")))
                .list();
    }

    /**
     * 从 System 归档负载中提取可选父资源引用。
     *
     * @param resourceType 资源类型
     * @param payloadJson 归档负载 JSON
     * @return 父资源引用
     */
    @Override
    public List<ArchiveResourceReference> parentResources(
            String resourceType,
            String payloadJson) {
        requireTable(resourceType);
        if ("WEBHOOK_DELIVERY".equals(resourceType)) {
            String subscriptionId = jsonText(
                    payloadJson,
                    "subscription_id");
            return subscriptionId == null
                    ? List.of()
                    : List.of(new ArchiveResourceReference(
                            "WEBHOOK_SUBSCRIPTION",
                            subscriptionId));
        }
        List<ArchiveResourceReference> parents = new ArrayList<>(2);
        String conversationId = jsonText(
                payloadJson,
                "conversation_id");
        if (conversationId != null) {
            parents.add(new ArchiveResourceReference(
                    "AGENT_CONVERSATION",
                    conversationId));
        }
        String runId = jsonText(payloadJson, "run_id");
        if (runId != null) {
            parents.add(new ArchiveResourceReference(
                    "AGENT_RUN",
                    runId));
        }
        return List.copyOf(parents);
    }

    /**
     * 读取归档 JSON 的顶层文本字段。
     *
     * @param payloadJson 归档负载
     * @param fieldName 固定字段名
     * @return 字段文本
     */
    private String jsonText(
            String payloadJson,
            String fieldName) {
        return jdbcClient.sql(
                        """
                        SELECT CAST(:payloadJson AS JSONB) ->> :fieldName
                        """)
                .param("payloadJson", payloadJson)
                .param("fieldName", fieldName)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /**
     * 仅在当前记录与导出负载完全一致时删除。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @param payloadJson 已导出的规范 JSON
     * @return 清理结果
     */
    @Override
    @Transactional
    public PurgeResult purge(
            String resourceType,
            String resourceId,
            String payloadJson) {
        ArchiveTable table = requireTable(resourceType);
        Optional<String> current = currentPayload(
                table,
                resourceId,
                true);
        if (current.isEmpty()) {
            return PurgeResult.ALREADY_ABSENT;
        }
        if (!current.orElseThrow().equals(payloadJson)) {
            return PurgeResult.CONFLICT;
        }
        int deleted = jdbcClient.sql(
                        "DELETE FROM %s WHERE id = :id"
                                .formatted(table.tableName()))
                .param("id", parseId(resourceId))
                .update();
        return deleted == 1
                ? PurgeResult.PURGED
                : PurgeResult.ALREADY_ABSENT;
    }

    /**
     * 恢复不存在的记录；已有相同内容视为幂等成功。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @param payloadJson 已校验的归档 JSON
     * @return 恢复结果
     */
    @Override
    @Transactional
    public RestoreResult restore(
            String resourceType,
            String resourceId,
            String payloadJson) {
        ArchiveTable table = requireTable(resourceType);
        validatePayloadId(resourceId, payloadJson);
        Optional<String> current = currentPayload(
                table,
                resourceId,
                true);
        if (current.isPresent()) {
            return current.orElseThrow().equals(payloadJson)
                    ? RestoreResult.IDEMPOTENT
                    : RestoreResult.CONFLICT;
        }
        String sql = """
                INSERT INTO %s
                OVERRIDING SYSTEM VALUE
                SELECT (
                    JSONB_POPULATE_RECORD(
                        NULL::%s,
                        CAST(:payloadJson AS JSONB)
                    )
                ).*
                """.formatted(table.tableName(), table.tableName());
        jdbcClient.sql(sql)
                .param("payloadJson", payloadJson)
                .update();
        return RestoreResult.RESTORED;
    }

    /**
     * 锁定并读取一条资源的规范 JSON。
     *
     * @param table 固定表描述
     * @param resourceId 资源主键
     * @param lock 是否锁定现有记录
     * @return 当前负载
     */
    private Optional<String> currentPayload(
            ArchiveTable table,
            String resourceId,
            boolean lock) {
        String sql = """
                SELECT TO_JSONB(resource)::TEXT
                FROM %s resource
                WHERE resource.id = :id
                %s
                """.formatted(
                table.tableName(),
                lock ? "FOR UPDATE" : "");
        return jdbcClient.sql(sql)
                .param("id", parseId(resourceId))
                .query(String.class)
                .optional();
    }

    /**
     * 查找固定注册的表描述。
     *
     * @param resourceType 资源类型
     * @return 表描述
     */
    private ArchiveTable requireTable(String resourceType) {
        ArchiveTable table = TABLES.get(resourceType);
        if (table == null) {
            throw new IllegalArgumentException(
                    "不支持的 System 归档资源类型");
        }
        return table;
    }

    /**
     * 将外部资源标识转换为数据库主键。
     *
     * @param resourceId 资源标识
     * @return 数据库主键
     */
    private long parseId(String resourceId) {
        try {
            return Long.parseLong(resourceId);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("归档资源主键格式无效", exception);
        }
    }

    /**
     * 校验归档清单主键与负载主键一致。
     *
     * @param resourceId 清单资源主键
     * @param payloadJson 归档负载
     */
    private void validatePayloadId(
            String resourceId,
            String payloadJson) {
        String payloadId = jdbcClient.sql(
                        """
                        SELECT CAST(:payloadJson AS JSONB) ->> 'id'
                        """)
                .param("payloadJson", payloadJson)
                .query(String.class)
                .single();
        if (!resourceId.equals(payloadId)) {
            throw new IllegalArgumentException("归档资源主键与负载不一致");
        }
    }

    private record ArchiveTable(
            String tableName,
            String timeColumn,
            String eligibilitySql,
            int restoreOrder) {
    }
}
