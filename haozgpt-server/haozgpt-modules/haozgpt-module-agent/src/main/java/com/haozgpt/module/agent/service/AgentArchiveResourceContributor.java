package com.haozgpt.module.agent.service;

import com.haozgpt.module.system.api.ArchiveReferenceGuardApi;
import com.haozgpt.module.system.api.ArchiveResourceContributor;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 显式归档 Agent 运行、消息和工具调用高增长事实。
 */
@Service
public class AgentArchiveResourceContributor
        implements ArchiveResourceContributor {

    private static final String AGENT_RUN = "AGENT_RUN";
    private static final String AGENT_MESSAGE = "AGENT_MESSAGE";
    private static final String AGENT_TOOL_CALL = "AGENT_TOOL_CALL";
    private static final Set<String> RESOURCE_TYPES =
            Set.of(AGENT_RUN, AGENT_MESSAGE, AGENT_TOOL_CALL);

    private final JdbcClient jdbcClient;
    private final ArchiveReferenceGuardApi referenceGuard;

    /**
     * 创建 Agent 资源归档器。
     *
     * @param jdbcClient JDBC 客户端
     * @param referenceGuard System 跨模块引用守卫
     */
    public AgentArchiveResourceContributor(
            JdbcClient jdbcClient,
            ArchiveReferenceGuardApi referenceGuard) {
        this.jdbcClient = jdbcClient;
        this.referenceGuard = referenceGuard;
    }

    /**
     * 返回 Agent 模块固定注册的归档资源类型。
     *
     * @return 资源类型集合
     */
    @Override
    public Set<String> supportedResourceTypes() {
        return RESOURCE_TYPES;
    }

    /**
     * 按资源类型导出有界历史终态记录。
     *
     * @param selection 归档选择条件
     * @return 待归档负载
     */
    @Override
    public List<ArchivePayload> export(ArchiveSelection selection) {
        requireSupported(selection.resourceType());
        return switch (selection.resourceType()) {
            case AGENT_RUN -> exportRuns(selection);
            case AGENT_MESSAGE -> exportMessages(selection);
            case AGENT_TOOL_CALL -> exportToolCalls(selection);
            default -> throw new IllegalArgumentException(
                    "不支持的 Agent 归档资源类型");
        };
    }

    /**
     * 从归档负载中提取会话和运行父资源引用。
     *
     * @param resourceType 资源类型
     * @param payloadJson 归档负载 JSON
     * @return 父资源引用
     */
    @Override
    public List<ArchiveResourceReference> parentResources(
            String resourceType,
            String payloadJson) {
        requireSupported(resourceType);
        ParentResourceIds parentIds = AGENT_RUN.equals(resourceType)
                ? jdbcClient.sql(
                                """
                                SELECT
                                    CAST(:payloadJson AS JSONB)
                                        -> 'run'
                                        ->> 'conversation_id'
                                        AS conversation_id,
                                    NULL::TEXT AS run_id
                                """)
                        .param("payloadJson", payloadJson)
                        .query((resultSet, rowNumber) ->
                                new ParentResourceIds(
                                        resultSet.getString(
                                                "conversation_id"),
                                        resultSet.getString("run_id")))
                        .single()
                : jdbcClient.sql(
                                """
                                SELECT
                                    CAST(:payloadJson AS JSONB)
                                        ->> 'conversation_id'
                                        AS conversation_id,
                                    CAST(:payloadJson AS JSONB)
                                        ->> 'run_id'
                                        AS run_id
                                """)
                        .param("payloadJson", payloadJson)
                        .query((resultSet, rowNumber) ->
                                new ParentResourceIds(
                                        resultSet.getString(
                                                "conversation_id"),
                                        resultSet.getString("run_id")))
                        .single();
        List<ArchiveResourceReference> parents = new ArrayList<>(2);
        if (parentIds.conversationId() != null) {
            parents.add(new ArchiveResourceReference(
                    "AGENT_CONVERSATION",
                    parentIds.conversationId()));
        }
        if (parentIds.runId() != null) {
            parents.add(new ArchiveResourceReference(
                    AGENT_RUN,
                    parentIds.runId()));
        }
        return List.copyOf(parents);
    }

    /**
     * 仅在负载和引用均未变化时清理热数据。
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
        requireSupported(resourceType);
        Optional<String> current = currentPayload(
                resourceType,
                resourceId);
        if (current.isEmpty()) {
            return PurgeResult.ALREADY_ABSENT;
        }
        if (!current.orElseThrow().equals(payloadJson)
                || hasBlockingReferences(resourceType, resourceId)) {
            return PurgeResult.CONFLICT;
        }
        int deleted = jdbcClient.sql(
                        "DELETE FROM %s WHERE id = :id"
                                .formatted(tableName(resourceType)))
                .param("id", parseId(resourceId))
                .update();
        return deleted == 1
                ? PurgeResult.PURGED
                : PurgeResult.ALREADY_ABSENT;
    }

    /**
     * 恢复不存在的 Agent 资源，相同内容视为幂等成功。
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
        requireSupported(resourceType);
        validatePayloadId(resourceType, resourceId, payloadJson);
        Optional<String> current = currentPayload(
                resourceType,
                resourceId);
        if (current.isPresent()) {
            return current.orElseThrow().equals(payloadJson)
                    ? RestoreResult.IDEMPOTENT
                    : RestoreResult.CONFLICT;
        }
        switch (resourceType) {
            case AGENT_RUN -> restoreRun(payloadJson);
            case AGENT_MESSAGE -> restoreMessage(payloadJson);
            case AGENT_TOOL_CALL -> restoreToolCall(payloadJson);
            default -> throw new IllegalArgumentException(
                    "不支持的 Agent 归档资源类型");
        }
        return RestoreResult.RESTORED;
    }

    /**
     * 导出没有任何外部引用的历史终态运行及自有子事实。
     *
     * @param selection 归档选择条件
     * @return 运行归档负载
     */
    private List<ArchivePayload> exportRuns(
            ArchiveSelection selection) {
        return jdbcClient.sql(
                        """
                        SELECT run.id::TEXT AS resource_id,
                               COALESCE(
                                   run.completed_at,
                                   run.started_at
                               ) AS occurred_at,
                               JSONB_BUILD_OBJECT(
                                   'run', TO_JSONB(run),
                                   'nodes', COALESCE((
                                       SELECT JSONB_AGG(
                                           TO_JSONB(node)
                                           ORDER BY node.id
                                       )
                                       FROM agent_run_node node
                                       WHERE node.run_id = run.id
                                   ), '[]'::JSONB),
                                   'knowledgeUsages', COALESCE((
                                       SELECT JSONB_AGG(
                                           TO_JSONB(usage)
                                           ORDER BY usage.id
                                       )
                                       FROM agent_run_knowledge_usage usage
                                       WHERE usage.run_id = run.id
                                   ), '[]'::JSONB)
                               )::TEXT AS payload_json
                        FROM agent_run run
                        WHERE COALESCE(
                                  run.completed_at,
                                  run.started_at
                              ) < :cutoff
                          AND run.status IN (
                              'SUCCEEDED', 'FAILED', 'CANCELLED'
                          )
                          AND NOT EXISTS (
                              SELECT 1
                              FROM agent_message message
                              WHERE message.run_id = run.id
                          )
                          AND NOT EXISTS (
                              SELECT 1
                              FROM agent_tool_call tool_call
                              WHERE tool_call.run_id = run.id
                          )
                          AND NOT EXISTS (
                              SELECT 1
                              FROM agent_channel_reply_delivery delivery
                              WHERE delivery.run_id = run.id
                          )
                          AND NOT EXISTS (
                              SELECT 1
                              FROM agent_evaluation_result result
                              WHERE result.agent_run_id = run.id
                          )
                          AND NOT EXISTS (
                              SELECT 1
                              FROM agent_quality_task quality_task
                              WHERE quality_task.source_type = 'AGENT_RUN'
                                AND quality_task.source_id = run.id
                          )
                        ORDER BY COALESCE(
                            run.completed_at,
                            run.started_at
                        ), run.id
                        LIMIT :limit
                        """)
                .param(
                        "cutoff",
                        selection.cutoff().atOffset(ZoneOffset.UTC))
                .param("limit", selection.limit())
                .query((resultSet, rowNumber) -> new ArchivePayload(
                        AGENT_RUN,
                        resultSet.getString("resource_id"),
                        10,
                        resultSet.getObject(
                                        "occurred_at",
                                        OffsetDateTime.class)
                                .toInstant(),
                        resultSet.getString("payload_json")))
                .list()
                .stream()
                .filter(payload -> !referenceGuard.hasExternalReferences(
                        AGENT_RUN,
                        payload.resourceId()))
                .toList();
    }

    /**
     * 导出没有附件、反馈或渠道投递引用的历史消息。
     *
     * @param selection 归档选择条件
     * @return 消息归档负载
     */
    private List<ArchivePayload> exportMessages(
            ArchiveSelection selection) {
        return jdbcClient.sql(
                        """
                        SELECT message.id::TEXT AS resource_id,
                               message.created_at AS occurred_at,
                               TO_JSONB(message)::TEXT AS payload_json
                        FROM agent_message message
                        WHERE message.created_at < :cutoff
                          AND NOT EXISTS (
                              SELECT 1
                              FROM agent_message_attachment attachment
                              WHERE attachment.message_id = message.id
                          )
                          AND NOT EXISTS (
                              SELECT 1
                              FROM agent_message_feedback feedback
                              WHERE feedback.message_id = message.id
                          )
                          AND NOT EXISTS (
                              SELECT 1
                              FROM agent_channel_reply_delivery delivery
                              WHERE delivery.message_id = message.id
                          )
                        ORDER BY message.created_at, message.id
                        LIMIT :limit
                        """)
                .param(
                        "cutoff",
                        selection.cutoff().atOffset(ZoneOffset.UTC))
                .param("limit", selection.limit())
                .query((resultSet, rowNumber) -> new ArchivePayload(
                        AGENT_MESSAGE,
                        resultSet.getString("resource_id"),
                        20,
                        resultSet.getObject(
                                        "occurred_at",
                                        OffsetDateTime.class)
                                .toInstant(),
                        resultSet.getString("payload_json")))
                .list();
    }

    /**
     * 导出历史终态工具调用。
     *
     * @param selection 归档选择条件
     * @return 工具调用归档负载
     */
    private List<ArchivePayload> exportToolCalls(
            ArchiveSelection selection) {
        return jdbcClient.sql(
                        """
                        SELECT tool_call.id::TEXT AS resource_id,
                               COALESCE(
                                   tool_call.completed_at,
                                   tool_call.created_at
                               ) AS occurred_at,
                               TO_JSONB(tool_call)::TEXT AS payload_json
                        FROM agent_tool_call tool_call
                        WHERE COALESCE(
                                  tool_call.completed_at,
                                  tool_call.created_at
                              ) < :cutoff
                          AND tool_call.call_status IN (
                              'SUCCEEDED', 'FAILED', 'REJECTED',
                              'EXPIRED', 'CANCELLED'
                          )
                        ORDER BY COALESCE(
                            tool_call.completed_at,
                            tool_call.created_at
                        ), tool_call.id
                        LIMIT :limit
                        """)
                .param(
                        "cutoff",
                        selection.cutoff().atOffset(ZoneOffset.UTC))
                .param("limit", selection.limit())
                .query((resultSet, rowNumber) -> new ArchivePayload(
                        AGENT_TOOL_CALL,
                        resultSet.getString("resource_id"),
                        30,
                        resultSet.getObject(
                                        "occurred_at",
                                        OffsetDateTime.class)
                                .toInstant(),
                        resultSet.getString("payload_json")))
                .list();
    }

    /**
     * 锁定并读取当前资源的规范 JSON。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @return 当前负载
     */
    private Optional<String> currentPayload(
            String resourceType,
            String resourceId) {
        long id = parseId(resourceId);
        return switch (resourceType) {
            case AGENT_RUN -> currentRunPayload(id);
            case AGENT_MESSAGE -> currentMessagePayload(id);
            case AGENT_TOOL_CALL -> jdbcClient.sql(
                            """
                            SELECT TO_JSONB(tool_call)::TEXT
                            FROM agent_tool_call tool_call
                            WHERE tool_call.id = :id
                            FOR UPDATE
                            """)
                    .param("id", id)
                    .query(String.class)
                    .optional();
            default -> throw new IllegalArgumentException(
                    "不支持的 Agent 归档资源类型");
        };
    }

    /**
     * 锁定并读取运行及自有子事实的规范 JSON。
     *
     * @param runId 运行主键
     * @return 当前运行负载
     */
    private Optional<String> currentRunPayload(long runId) {
        return jdbcClient.sql(
                        """
                        SELECT JSONB_BUILD_OBJECT(
                                   'run', TO_JSONB(run),
                                   'nodes', COALESCE((
                                       SELECT JSONB_AGG(
                                           TO_JSONB(node)
                                           ORDER BY node.id
                                       )
                                       FROM agent_run_node node
                                       WHERE node.run_id = run.id
                                   ), '[]'::JSONB),
                                   'knowledgeUsages', COALESCE((
                                       SELECT JSONB_AGG(
                                           TO_JSONB(usage)
                                           ORDER BY usage.id
                                       )
                                       FROM agent_run_knowledge_usage usage
                                       WHERE usage.run_id = run.id
                                   ), '[]'::JSONB)
                               )::TEXT
                        FROM agent_run run
                        WHERE run.id = :id
                        FOR UPDATE
                        """)
                .param("id", runId)
                .query(String.class)
                .optional();
    }

    /**
     * 锁定并读取消息的规范 JSON。
     *
     * @param messageId 消息主键
     * @return 当前消息负载
     */
    private Optional<String> currentMessagePayload(long messageId) {
        return jdbcClient.sql(
                        """
                        SELECT TO_JSONB(message)::TEXT
                        FROM agent_message message
                        WHERE message.id = :id
                        FOR UPDATE
                        """)
                .param("id", messageId)
                .query(String.class)
                .optional();
    }

    /**
     * 判断当前资源是否出现归档负载之外的阻断引用。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @return 是否存在阻断引用
     */
    private boolean hasBlockingReferences(
            String resourceType,
            String resourceId) {
        long id = parseId(resourceId);
        return switch (resourceType) {
            case AGENT_RUN -> hasAgentRunReferences(id)
                    || referenceGuard.hasExternalReferences(
                            AGENT_RUN,
                            resourceId);
            case AGENT_MESSAGE -> hasMessageReferences(id);
            case AGENT_TOOL_CALL -> false;
            default -> true;
        };
    }

    /**
     * 检查运行是否仍被 Agent 模块其他事实引用。
     *
     * @param runId 运行主键
     * @return 是否存在阻断引用
     */
    private boolean hasAgentRunReferences(long runId) {
        return jdbcClient.sql(
                        """
                        SELECT
                            EXISTS (
                                SELECT 1
                                FROM agent_message
                                WHERE run_id = :runId
                            )
                            OR EXISTS (
                                SELECT 1
                                FROM agent_tool_call
                                WHERE run_id = :runId
                            )
                            OR EXISTS (
                                SELECT 1
                                FROM agent_channel_reply_delivery
                                WHERE run_id = :runId
                            )
                            OR EXISTS (
                                SELECT 1
                                FROM agent_evaluation_result
                                WHERE agent_run_id = :runId
                            )
                            OR EXISTS (
                                SELECT 1
                                FROM agent_quality_task
                                WHERE source_type = 'AGENT_RUN'
                                  AND source_id = :runId
                            )
                        """)
                .param("runId", runId)
                .query(Boolean.class)
                .single();
    }

    /**
     * 检查消息是否仍被附件、反馈或渠道投递事实引用。
     *
     * @param messageId 消息主键
     * @return 是否存在阻断引用
     */
    private boolean hasMessageReferences(long messageId) {
        return jdbcClient.sql(
                        """
                        SELECT
                            EXISTS (
                                SELECT 1
                                FROM agent_message_attachment
                                WHERE message_id = :messageId
                            )
                            OR EXISTS (
                                SELECT 1
                                FROM agent_message_feedback
                                WHERE message_id = :messageId
                            )
                            OR EXISTS (
                                SELECT 1
                                FROM agent_channel_reply_delivery
                                WHERE message_id = :messageId
                            )
                        """)
                .param("messageId", messageId)
                .query(Boolean.class)
                .single();
    }

    /**
     * 恢复运行及自有节点、知识使用事实。
     *
     * @param payloadJson 运行归档负载
     */
    private void restoreRun(String payloadJson) {
        insertRecord(
                "agent_run",
                "CAST(:payloadJson AS JSONB) -> 'run'",
                payloadJson);
        insertRecordSet(
                "agent_run_node",
                "CAST(:payloadJson AS JSONB) -> 'nodes'",
                payloadJson);
        insertRecordSet(
                "agent_run_knowledge_usage",
                "CAST(:payloadJson AS JSONB) -> 'knowledgeUsages'",
                payloadJson);
    }

    /**
     * 恢复一条无附件消息。
     *
     * @param payloadJson 消息归档负载
     */
    private void restoreMessage(String payloadJson) {
        insertRecord(
                "agent_message",
                "CAST(:payloadJson AS JSONB)",
                payloadJson);
    }

    /**
     * 恢复一条工具调用。
     *
     * @param payloadJson 工具调用归档负载
     */
    private void restoreToolCall(String payloadJson) {
        insertRecord(
                "agent_tool_call",
                "CAST(:payloadJson AS JSONB)",
                payloadJson);
    }

    /**
     * 通过固定表类型恢复一条 PostgreSQL 复合记录。
     *
     * @param tableName 编译期固定表名
     * @param payloadExpression 固定 JSON 表达式
     * @param payloadJson 归档负载
     */
    private void insertRecord(
            String tableName,
            String payloadExpression,
            String payloadJson) {
        String sql = """
                INSERT INTO %s
                OVERRIDING SYSTEM VALUE
                SELECT (
                    JSONB_POPULATE_RECORD(
                        NULL::%s,
                        %s
                    )
                ).*
                """.formatted(
                tableName,
                tableName,
                payloadExpression);
        jdbcClient.sql(sql)
                .param("payloadJson", payloadJson)
                .update();
    }

    /**
     * 通过固定表类型恢复一组 PostgreSQL 复合记录。
     *
     * @param tableName 编译期固定表名
     * @param payloadExpression 固定 JSON 数组表达式
     * @param payloadJson 归档负载
     */
    private void insertRecordSet(
            String tableName,
            String payloadExpression,
            String payloadJson) {
        String sql = """
                INSERT INTO %s
                OVERRIDING SYSTEM VALUE
                SELECT restored.*
                FROM JSONB_POPULATE_RECORDSET(
                    NULL::%s,
                    %s
                ) restored
                """.formatted(
                tableName,
                tableName,
                payloadExpression);
        jdbcClient.sql(sql)
                .param("payloadJson", payloadJson)
                .update();
    }

    /**
     * 校验归档清单主键与负载内主键一致。
     *
     * @param resourceType 资源类型
     * @param resourceId 清单资源主键
     * @param payloadJson 归档负载
     */
    private void validatePayloadId(
            String resourceType,
            String resourceId,
            String payloadJson) {
        String idExpression = switch (resourceType) {
            case AGENT_RUN ->
                    "CAST(:payloadJson AS JSONB) -> 'run' ->> 'id'";
            case AGENT_MESSAGE ->
                    "CAST(:payloadJson AS JSONB) ->> 'id'";
            case AGENT_TOOL_CALL ->
                    "CAST(:payloadJson AS JSONB) ->> 'id'";
            default -> throw new IllegalArgumentException(
                    "不支持的 Agent 归档资源类型");
        };
        String payloadId = jdbcClient.sql("SELECT " + idExpression)
                .param("payloadJson", payloadJson)
                .query(String.class)
                .single();
        if (!resourceId.equals(payloadId)) {
            throw new IllegalArgumentException("归档资源主键与负载不一致");
        }
    }

    /**
     * 返回固定资源类型对应的热数据表。
     *
     * @param resourceType 资源类型
     * @return 固定表名
     */
    private String tableName(String resourceType) {
        return switch (resourceType) {
            case AGENT_RUN -> "agent_run";
            case AGENT_MESSAGE -> "agent_message";
            case AGENT_TOOL_CALL -> "agent_tool_call";
            default -> throw new IllegalArgumentException(
                    "不支持的 Agent 归档资源类型");
        };
    }

    /**
     * 校验资源类型由当前归档器显式支持。
     *
     * @param resourceType 资源类型
     */
    private void requireSupported(String resourceType) {
        if (!RESOURCE_TYPES.contains(resourceType)) {
            throw new IllegalArgumentException(
                    "不支持的 Agent 归档资源类型");
        }
    }

    /**
     * 将资源标识转换为数据库主键。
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

    private record ParentResourceIds(
            String conversationId,
            String runId) {
    }
}
