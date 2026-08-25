package com.haozgpt.module.agent.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ToolCallRepository {

    private static final String AUDIT_FROM =
            """
            FROM agent_tool_call tool_call
            JOIN agent_run run ON run.id = tool_call.run_id
            JOIN agent_definition agent ON agent.id = run.agent_id
            JOIN agent_tool tool ON tool.id = tool_call.tool_id
            LEFT JOIN agent_run_node node ON node.id = tool_call.run_node_id
            WHERE 1 = 1
            """;

    private final JdbcClient jdbcClient;

    /**
     * 创建工具调用仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public ToolCallRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 创建一条工具调用和确认审计事实。
     *
     * @param command 创建参数
     * @return 工具调用主键
     */
    public long create(ToolCallCreateCommand command) {
        while (true) {
            try {
                return insert(command);
            } catch (DuplicateKeyException exception) {
                if (!isCallSequenceConflict(exception)) {
                    throw exception;
                }
            }
        }
    }

    /**
     * 按当前运行内最大序号插入一条工具调用。
     *
     * @param command 创建参数
     * @return 工具调用主键
     */
    private long insert(ToolCallCreateCommand command) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_tool_call (
                            run_id, run_node_id, conversation_id, tool_id,
                            call_sequence, request_id, trace_id,
                            call_status, confirmation_status, security_status,
                            risk_level, request_summary,
                            confirmation_token_digest, confirmation_expires_at
                        )
                        SELECT
                            :runId, node.id, :conversationId, :toolId,
                            COALESCE((
                                SELECT MAX(existing.call_sequence)
                                FROM agent_tool_call existing
                                WHERE existing.run_id = :runId
                            ), 0) + 1,
                            :requestId, :traceId,
                            :callStatus, :confirmationStatus, 'PENDING',
                            :riskLevel, CAST(:requestSummary AS JSONB),
                            :confirmationTokenDigest, :confirmationExpiresAt
                        FROM agent_run_node node
                        WHERE node.run_id = :runId
                          AND node.node_id = :nodeId
                        RETURNING id
                        """)
                .param("runId", command.runId())
                .param("nodeId", command.nodeId())
                .param("conversationId", command.conversationId(), Types.BIGINT)
                .param("toolId", command.toolId())
                .param("requestId", command.requestId(), Types.VARCHAR)
                .param("traceId", command.traceId(), Types.VARCHAR)
                .param("callStatus", command.callStatus())
                .param("confirmationStatus", command.confirmationStatus())
                .param("riskLevel", command.riskLevel())
                .param("requestSummary", command.requestSummary())
                .param(
                        "confirmationTokenDigest",
                        command.confirmationTokenDigest(),
                        Types.VARCHAR)
                .param(
                        "confirmationExpiresAt",
                        command.confirmationExpiresAt(),
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .query(Long.class)
                .single();
    }

    /**
     * 使用一次性摘要原子提交同意或拒绝决定。
     *
     * @param toolCallId 工具调用主键
     * @param tokenDigest 一次性凭证摘要
     * @param decision 决定
     * @param now 当前时间
     * @return 当前确认结果
     */
    public ConfirmationResolution resolveConfirmation(
            long toolCallId,
            String tokenDigest,
            String decision,
            OffsetDateTime now) {
        if (!"APPROVE".equals(decision) && !"REJECT".equals(decision)) {
            throw new IllegalArgumentException("确认决定只允许 APPROVE 或 REJECT");
        }
        String confirmationStatus = "APPROVE".equals(decision) ? "APPROVED" : "REJECTED";
        String callStatus = "APPROVE".equals(decision) ? "PENDING" : "REJECTED";
        Optional<ConfirmationResolution> updated = jdbcClient.sql(
                        """
                        UPDATE agent_tool_call
                        SET confirmation_status = :confirmationStatus,
                            call_status = :callStatus,
                            confirmed_at = :now,
                            completed_at = CASE
                                WHEN :callStatus = 'REJECTED' THEN :now
                                ELSE completed_at
                            END
                        WHERE id = :toolCallId
                          AND confirmation_token_digest = :tokenDigest
                          AND confirmation_status = 'PENDING'
                          AND confirmation_expires_at > :now
                        RETURNING id, confirmation_status, call_status
                        """)
                .param("confirmationStatus", confirmationStatus)
                .param("callStatus", callStatus)
                .param("now", now)
                .param("toolCallId", toolCallId)
                .param("tokenDigest", tokenDigest)
                .query((resultSet, rowNumber) -> new ConfirmationResolution(
                        resultSet.getLong("id"),
                        resultSet.getString("confirmation_status"),
                        resultSet.getString("call_status"),
                        true))
                .optional();
        if (updated.isPresent()) {
            return updated.orElseThrow();
        }
        expireConfirmation(toolCallId, tokenDigest, now);
        return jdbcClient.sql(
                        """
                        SELECT id, confirmation_status, call_status
                        FROM agent_tool_call
                        WHERE id = :toolCallId
                          AND confirmation_token_digest = :tokenDigest
                        """)
                .param("toolCallId", toolCallId)
                .param("tokenDigest", tokenDigest)
                .query((resultSet, rowNumber) -> new ConfirmationResolution(
                        resultSet.getLong("id"),
                        resultSet.getString("confirmation_status"),
                        resultSet.getString("call_status"),
                        false))
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("工具确认凭证无效"));
    }

    /**
     * 判断工具调用是否属于指定 API Key 创建的运行。
     *
     * @param toolCallId 工具调用主键
     * @param apiKeyId API Key 主键
     * @return 是否属于当前 API Key
     */
    public boolean isOwnedByApiKey(long toolCallId, long apiKeyId) {
        return jdbcClient.sql(
                        """
                        SELECT EXISTS (
                            SELECT 1
                            FROM agent_tool_call tool_call
                            JOIN agent_run run ON run.id = tool_call.run_id
                            WHERE tool_call.id = :toolCallId
                              AND run.api_key_id = :apiKeyId
                        )
                        """)
                .param("toolCallId", toolCallId)
                .param("apiKeyId", apiKeyId)
                .query(Boolean.class)
                .single();
    }

    /**
     * 判断唯一键异常是否来自同一运行的调用序号竞争。
     *
     * @param exception 唯一键异常
     * @return 是否需要重新分配调用序号
     */
    private boolean isCallSequenceConflict(DuplicateKeyException exception) {
        Throwable cause = exception;
        while (cause != null) {
            if (cause.getMessage() != null
                    && cause.getMessage().contains("uk_agent_tool_call_sequence")) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    /**
     * 按管理筛选条件查询工具调用审计分页。
     *
     * @param query 审计筛选和分页参数
     * @return 当前页记录和筛选后的总数
     */
    public ToolCallAuditPage findAuditPage(ToolCallAuditQuery query) {
        validateAuditQuery(query);
        String auditFilters = buildAuditFilters(query);
        long total = bindAuditFilters(
                        jdbcClient.sql("SELECT COUNT(*) " + auditFilters),
                        query)
                .query(Long.class)
                .single();
        List<ToolCallAuditRecord> items = bindAuditFilters(
                        jdbcClient.sql(
                                """
                                SELECT
                                    tool_call.id,
                                    tool_call.run_id,
                                    tool_call.run_node_id,
                                    node.node_id,
                                    run.agent_id,
                                    agent.name AS agent_name,
                                    tool_call.conversation_id,
                                    tool_call.tool_id,
                                    tool.name AS tool_name,
                                    tool_call.call_sequence,
                                    tool_call.request_id,
                                    tool_call.trace_id,
                                    tool_call.call_status,
                                    tool_call.confirmation_status,
                                    tool_call.security_status,
                                    tool_call.risk_level,
                                    tool_call.http_status,
                                    tool_call.request_summary::TEXT,
                                    tool_call.response_summary::TEXT,
                                    tool_call.error_type,
                                    tool_call.error_summary,
                                    tool_call.confirmation_expires_at,
                                    tool_call.confirmed_by_user_id,
                                    tool_call.confirmed_at,
                                    tool_call.started_at,
                                    tool_call.completed_at,
                                    tool_call.duration_ms,
                                    tool_call.created_at
                                """
                                        + auditFilters
                                        + """
                                ORDER BY tool_call.created_at DESC, tool_call.id DESC
                                LIMIT :limit OFFSET :offset
                                """),
                        query)
                .param("limit", query.limit())
                .param("offset", query.offset())
                .query(this::mapAuditRecord)
                .list();
        return new ToolCallAuditPage(items, total);
    }

    /**
     * 根据非空筛选值生成工具调用审计查询条件。
     *
     * @param query 审计筛选参数
     * @return 带关联表和筛选条件的 SQL
     */
    private String buildAuditFilters(ToolCallAuditQuery query) {
        StringBuilder sql = new StringBuilder(AUDIT_FROM);
        if (query.createdFrom() != null) {
            sql.append(" AND tool_call.created_at >= :createdFrom\n");
        }
        if (query.createdTo() != null) {
            sql.append(" AND tool_call.created_at <= :createdTo\n");
        }
        if (query.agentId() != null) {
            sql.append(" AND run.agent_id = :agentId\n");
        }
        if (query.toolId() != null) {
            sql.append(" AND tool_call.tool_id = :toolId\n");
        }
        if (query.conversationId() != null) {
            sql.append(" AND tool_call.conversation_id = :conversationId\n");
        }
        if (query.callStatus() != null) {
            sql.append(" AND tool_call.call_status = :callStatus\n");
        }
        if (query.securityStatus() != null) {
            sql.append(" AND tool_call.security_status = :securityStatus\n");
        }
        if (query.httpStatus() != null) {
            sql.append(" AND tool_call.http_status = :httpStatus\n");
        }
        return sql.toString();
    }

    /**
     * 绑定工具调用审计的可选筛选条件。
     *
     * @param statement 待执行 SQL
     * @param query 审计筛选参数
     * @return 已绑定参数的 SQL
     */
    private JdbcClient.StatementSpec bindAuditFilters(
            JdbcClient.StatementSpec statement,
            ToolCallAuditQuery query) {
        JdbcClient.StatementSpec boundStatement = statement;
        if (query.createdFrom() != null) {
            boundStatement = boundStatement.param("createdFrom", query.createdFrom());
        }
        if (query.createdTo() != null) {
            boundStatement = boundStatement.param("createdTo", query.createdTo());
        }
        if (query.agentId() != null) {
            boundStatement = boundStatement.param("agentId", query.agentId());
        }
        if (query.toolId() != null) {
            boundStatement = boundStatement.param("toolId", query.toolId());
        }
        if (query.conversationId() != null) {
            boundStatement =
                    boundStatement.param("conversationId", query.conversationId());
        }
        if (query.callStatus() != null) {
            boundStatement = boundStatement.param("callStatus", query.callStatus());
        }
        if (query.securityStatus() != null) {
            boundStatement =
                    boundStatement.param("securityStatus", query.securityStatus());
        }
        if (query.httpStatus() != null) {
            boundStatement = boundStatement.param("httpStatus", query.httpStatus());
        }
        return boundStatement;
    }

    /**
     * 将数据库行转换为工具调用审计记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 工具调用审计记录
     * @throws SQLException 字段读取失败
     */
    private ToolCallAuditRecord mapAuditRecord(ResultSet resultSet, int rowNumber)
            throws SQLException {
        return new ToolCallAuditRecord(
                resultSet.getLong("id"),
                resultSet.getLong("run_id"),
                resultSet.getObject("run_node_id", Long.class),
                resultSet.getString("node_id"),
                resultSet.getLong("agent_id"),
                resultSet.getString("agent_name"),
                resultSet.getObject("conversation_id", Long.class),
                resultSet.getLong("tool_id"),
                resultSet.getString("tool_name"),
                resultSet.getInt("call_sequence"),
                resultSet.getString("request_id"),
                resultSet.getString("trace_id"),
                resultSet.getString("call_status"),
                resultSet.getString("confirmation_status"),
                resultSet.getString("security_status"),
                resultSet.getString("risk_level"),
                resultSet.getObject("http_status", Integer.class),
                resultSet.getString("request_summary"),
                resultSet.getString("response_summary"),
                resultSet.getString("error_type"),
                resultSet.getString("error_summary"),
                resultSet.getObject("confirmation_expires_at", OffsetDateTime.class),
                resultSet.getObject("confirmed_by_user_id", Long.class),
                resultSet.getObject("confirmed_at", OffsetDateTime.class),
                resultSet.getObject("started_at", OffsetDateTime.class),
                resultSet.getObject("completed_at", OffsetDateTime.class),
                resultSet.getObject("duration_ms", Long.class),
                resultSet.getObject("created_at", OffsetDateTime.class));
    }

    /**
     * 校验审计分页参数，避免无效页码进入数据库。
     *
     * @param query 审计筛选和分页参数
     */
    private void validateAuditQuery(ToolCallAuditQuery query) {
        if (query == null) {
            throw new IllegalArgumentException("工具调用审计查询不能为空");
        }
        if (query.offset() < 0 || query.limit() <= 0) {
            throw new IllegalArgumentException("工具调用审计分页参数必须为正数");
        }
    }

    /**
     * 把仍在等待且已经到期的确认标记为过期。
     *
     * @param toolCallId 工具调用主键
     * @param tokenDigest 一次性凭证摘要
     * @param now 当前时间
     */
    private void expireConfirmation(
            long toolCallId,
            String tokenDigest,
            OffsetDateTime now) {
        jdbcClient.sql(
                        """
                        UPDATE agent_tool_call
                        SET confirmation_status = 'EXPIRED',
                            call_status = 'EXPIRED',
                            completed_at = :now
                        WHERE id = :toolCallId
                          AND confirmation_token_digest = :tokenDigest
                          AND confirmation_status = 'PENDING'
                          AND confirmation_expires_at <= :now
                        """)
                .param("now", now)
                .param("toolCallId", toolCallId)
                .param("tokenDigest", tokenDigest)
                .update();
    }

    /**
     * 把待执行工具原子领取为运行中。
     *
     * @param toolCallId 工具调用主键
     * @return 是否领取成功
     */
    public boolean markRunning(long toolCallId) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_tool_call
                        SET call_status = 'RUNNING',
                            security_status = 'ALLOWED',
                            started_at = CURRENT_TIMESTAMP
                        WHERE id = :toolCallId
                          AND call_status = 'PENDING'
                          AND confirmation_status IN ('NOT_REQUIRED', 'APPROVED')
                        """)
                .param("toolCallId", toolCallId)
                .update() == 1;
    }

    /**
     * 保存工具成功结果和耗时。
     *
     * @param toolCallId 工具调用主键
     * @param httpStatus 可选 HTTP 状态
     * @param responseSummary 脱敏响应摘要
     * @param durationMs 执行耗时
     */
    public void markSucceeded(
            long toolCallId,
            Integer httpStatus,
            String responseSummary,
            long durationMs) {
        jdbcClient.sql(
                        """
                        UPDATE agent_tool_call
                        SET call_status = 'SUCCEEDED',
                            security_status = 'ALLOWED',
                            http_status = :httpStatus,
                            response_summary = CAST(:responseSummary AS JSONB),
                            completed_at = CURRENT_TIMESTAMP,
                            duration_ms = :durationMs
                        WHERE id = :toolCallId
                          AND call_status = 'RUNNING'
                        """)
                .param("toolCallId", toolCallId)
                .param("httpStatus", httpStatus, Types.INTEGER)
                .param("responseSummary", responseSummary)
                .param("durationMs", durationMs)
                .update();
    }

    /**
     * 保存工具失败或安全阻断事实。
     *
     * @param toolCallId 工具调用主键
     * @param securityStatus 安全状态
     * @param httpStatus 可选 HTTP 状态
     * @param errorType 稳定错误类型
     * @param errorSummary 脱敏错误摘要
     * @param durationMs 执行耗时
     */
    public void markFailed(
            long toolCallId,
            String securityStatus,
            Integer httpStatus,
            String errorType,
            String errorSummary,
            long durationMs) {
        jdbcClient.sql(
                        """
                        UPDATE agent_tool_call
                        SET call_status = 'FAILED',
                            security_status = :securityStatus,
                            http_status = :httpStatus,
                            error_type = :errorType,
                            error_summary = :errorSummary,
                            completed_at = CURRENT_TIMESTAMP,
                            duration_ms = :durationMs
                        WHERE id = :toolCallId
                          AND call_status IN ('PENDING', 'RUNNING')
                        """)
                .param("toolCallId", toolCallId)
                .param("securityStatus", securityStatus)
                .param("httpStatus", httpStatus, Types.INTEGER)
                .param("errorType", errorType)
                .param("errorSummary", errorSummary)
                .param("durationMs", durationMs)
                .update();
    }

    /**
     * 标记确认超时。
     *
     * @param toolCallId 工具调用主键
     */
    public void markExpired(long toolCallId) {
        jdbcClient.sql(
                        """
                        UPDATE agent_tool_call
                        SET confirmation_status = 'EXPIRED',
                            call_status = 'EXPIRED',
                            completed_at = CURRENT_TIMESTAMP
                        WHERE id = :toolCallId
                          AND confirmation_status = 'PENDING'
                        """)
                .param("toolCallId", toolCallId)
                .update();
    }

    /**
     * 标记等待中的工具调用已取消。
     *
     * @param toolCallId 工具调用主键
     */
    public void markCancelled(long toolCallId) {
        jdbcClient.sql(
                        """
                        UPDATE agent_tool_call
                        SET confirmation_status = 'CANCELLED',
                            call_status = 'CANCELLED',
                            completed_at = CURRENT_TIMESTAMP
                        WHERE id = :toolCallId
                          AND confirmation_status = 'PENDING'
                        """)
                .param("toolCallId", toolCallId)
                .update();
    }

    public record ToolCallCreateCommand(
            long runId,
            String nodeId,
            Long conversationId,
            long toolId,
            String requestId,
            String traceId,
            String callStatus,
            String confirmationStatus,
            String riskLevel,
            String requestSummary,
            String confirmationTokenDigest,
            OffsetDateTime confirmationExpiresAt) {
    }

    public record ConfirmationResolution(
            long toolCallId,
            String confirmationStatus,
            String callStatus,
            boolean accepted) {
    }

    public record ToolCallAuditQuery(
            OffsetDateTime createdFrom,
            OffsetDateTime createdTo,
            Long agentId,
            Long toolId,
            Long conversationId,
            String callStatus,
            String securityStatus,
            Integer httpStatus,
            int offset,
            int limit) {
    }

    public record ToolCallAuditPage(
            List<ToolCallAuditRecord> items,
            long total) {
    }

    public record ToolCallAuditRecord(
            long id,
            long runId,
            Long runNodeId,
            String nodeId,
            long agentId,
            String agentName,
            Long conversationId,
            long toolId,
            String toolName,
            int callSequence,
            String requestId,
            String traceId,
            String callStatus,
            String confirmationStatus,
            String securityStatus,
            String riskLevel,
            Integer httpStatus,
            String requestSummary,
            String responseSummary,
            String errorType,
            String errorSummary,
            OffsetDateTime confirmationExpiresAt,
            Long confirmedByUserId,
            OffsetDateTime confirmedAt,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            Long durationMs,
            OffsetDateTime createdAt) {
    }
}
