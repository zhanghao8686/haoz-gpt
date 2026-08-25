package com.haozgpt.module.system.repository;

import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OpenApiAccessLogRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建开放访问日志仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public OpenApiAccessLogRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 分页查询开放访问日志。
     *
     * @param query 查询条件
     * @return 访问日志分页
     */
    public AccessLogPageRecord findPage(AccessLogQuery query) {
        int offset = (query.page() - 1) * query.size();
        List<AccessLogRecord> items = jdbcClient.sql(
                        """
                        SELECT id, access_type, api_key_id, channel_id,
                               agent_id, knowledge_base_id,
                               conversation_id, run_id, request_id,
                               trace_id, external_event_id,
                               idempotency_key, request_digest,
                               http_method, path_template,
                               response_status, risk_level, duration_ms,
                               error_type, error_summary,
                               subject_key_hash, created_at
                        FROM sys_open_api_access_log
                        WHERE (
                            CAST(:requestId AS VARCHAR) IS NULL
                            OR request_id = :requestId
                        )
                          AND (
                            CAST(:traceId AS VARCHAR) IS NULL
                            OR trace_id = :traceId
                          )
                          AND (
                            CAST(:apiKeyId AS BIGINT) IS NULL
                            OR api_key_id = :apiKeyId
                          )
                          AND (
                            CAST(:pathTemplate AS VARCHAR) IS NULL
                            OR path_template = :pathTemplate
                          )
                          AND (
                            CAST(:responseStatus AS INTEGER) IS NULL
                            OR response_status = :responseStatus
                          )
                        ORDER BY created_at DESC, id DESC
                        LIMIT :size OFFSET :offset
                        """)
                .param(
                        "requestId",
                        query.requestId(),
                        java.sql.Types.VARCHAR)
                .param(
                        "traceId",
                        query.traceId(),
                        java.sql.Types.VARCHAR)
                .param(
                        "apiKeyId",
                        query.apiKeyId(),
                        java.sql.Types.BIGINT)
                .param(
                        "pathTemplate",
                        query.pathTemplate(),
                        java.sql.Types.VARCHAR)
                .param(
                        "responseStatus",
                        query.responseStatus(),
                        java.sql.Types.INTEGER)
                .param("size", query.size())
                .param("offset", offset)
                .query(this::mapRecord)
                .list();
        long total = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM sys_open_api_access_log
                        WHERE (
                            CAST(:requestId AS VARCHAR) IS NULL
                            OR request_id = :requestId
                        )
                          AND (
                            CAST(:traceId AS VARCHAR) IS NULL
                            OR trace_id = :traceId
                          )
                          AND (
                            CAST(:apiKeyId AS BIGINT) IS NULL
                            OR api_key_id = :apiKeyId
                          )
                          AND (
                            CAST(:pathTemplate AS VARCHAR) IS NULL
                            OR path_template = :pathTemplate
                          )
                          AND (
                            CAST(:responseStatus AS INTEGER) IS NULL
                            OR response_status = :responseStatus
                          )
                        """)
                .param(
                        "requestId",
                        query.requestId(),
                        java.sql.Types.VARCHAR)
                .param(
                        "traceId",
                        query.traceId(),
                        java.sql.Types.VARCHAR)
                .param(
                        "apiKeyId",
                        query.apiKeyId(),
                        java.sql.Types.BIGINT)
                .param(
                        "pathTemplate",
                        query.pathTemplate(),
                        java.sql.Types.VARCHAR)
                .param(
                        "responseStatus",
                        query.responseStatus(),
                        java.sql.Types.INTEGER)
                .query(Long.class)
                .single();
        return new AccessLogPageRecord(items, total);
    }

    /**
     * 幂等保存或补全一次开放 API 访问事实。
     *
     * @param record 访问日志
     */
    public void save(AccessLogRecord record) {
        jdbcClient.sql(
                        """
                        INSERT INTO sys_open_api_access_log (
                            access_type, api_key_id, channel_id,
                            agent_id, knowledge_base_id,
                            conversation_id, run_id, request_id,
                            trace_id, external_event_id,
                            idempotency_key, request_digest,
                            http_method, path_template,
                            response_status, risk_level, duration_ms,
                            error_type, error_summary,
                            subject_key_hash, created_at
                        )
                        VALUES (
                            :accessType, :apiKeyId, :channelId,
                            :agentId, :knowledgeBaseId,
                            :conversationId, :runId, :requestId,
                            :traceId, :externalEventId,
                            :idempotencyKey, :requestDigest,
                            :httpMethod, :pathTemplate,
                            :responseStatus, :riskLevel, :durationMs,
                            :errorType, :errorSummary,
                            :subjectKeyHash, :createdAt
                        )
                        ON CONFLICT (request_id) DO UPDATE
                        SET api_key_id = COALESCE(
                                EXCLUDED.api_key_id,
                                sys_open_api_access_log.api_key_id
                            ),
                            trace_id = EXCLUDED.trace_id,
                            idempotency_key =
                                EXCLUDED.idempotency_key,
                            http_method = EXCLUDED.http_method,
                            path_template = EXCLUDED.path_template,
                            response_status =
                                EXCLUDED.response_status,
                            risk_level = EXCLUDED.risk_level,
                            duration_ms = EXCLUDED.duration_ms,
                            error_type = EXCLUDED.error_type,
                            error_summary = EXCLUDED.error_summary
                        """)
                .param("accessType", record.accessType())
                .param(
                        "apiKeyId",
                        record.apiKeyId(),
                        java.sql.Types.BIGINT)
                .param(
                        "channelId",
                        record.channelId(),
                        java.sql.Types.BIGINT)
                .param(
                        "agentId",
                        record.agentId(),
                        java.sql.Types.BIGINT)
                .param(
                        "knowledgeBaseId",
                        record.knowledgeBaseId(),
                        java.sql.Types.BIGINT)
                .param(
                        "conversationId",
                        record.conversationId(),
                        java.sql.Types.BIGINT)
                .param(
                        "runId",
                        record.runId(),
                        java.sql.Types.BIGINT)
                .param("requestId", record.requestId())
                .param("traceId", record.traceId())
                .param(
                        "externalEventId",
                        record.externalEventId(),
                        java.sql.Types.VARCHAR)
                .param(
                        "idempotencyKey",
                        record.idempotencyKey(),
                        java.sql.Types.VARCHAR)
                .param(
                        "requestDigest",
                        record.requestDigest(),
                        java.sql.Types.VARCHAR)
                .param("httpMethod", record.httpMethod())
                .param("pathTemplate", record.pathTemplate())
                .param(
                        "responseStatus",
                        record.responseStatus(),
                        java.sql.Types.INTEGER)
                .param("riskLevel", record.riskLevel())
                .param(
                        "durationMs",
                        record.durationMs(),
                        java.sql.Types.BIGINT)
                .param(
                        "errorType",
                        record.errorType(),
                        java.sql.Types.VARCHAR)
                .param(
                        "errorSummary",
                        record.errorSummary(),
                        java.sql.Types.VARCHAR)
                .param(
                        "subjectKeyHash",
                        record.subjectKeyHash(),
                        java.sql.Types.VARCHAR)
                .param("createdAt", record.createdAt())
                .update();
    }

    /**
     * 映射开放访问日志查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 开放访问日志
     * @throws java.sql.SQLException 字段读取失败
     */
    private AccessLogRecord mapRecord(
            java.sql.ResultSet resultSet,
            int rowNumber) throws java.sql.SQLException {
        return new AccessLogRecord(
                resultSet.getLong("id"),
                resultSet.getString("access_type"),
                resultSet.getObject("api_key_id", Long.class),
                resultSet.getObject("channel_id", Long.class),
                resultSet.getObject("agent_id", Long.class),
                resultSet.getObject(
                        "knowledge_base_id",
                        Long.class),
                resultSet.getObject(
                        "conversation_id",
                        Long.class),
                resultSet.getObject("run_id", Long.class),
                resultSet.getString("request_id"),
                resultSet.getString("trace_id"),
                resultSet.getString("external_event_id"),
                resultSet.getString("idempotency_key"),
                resultSet.getString("request_digest"),
                resultSet.getString("http_method"),
                resultSet.getString("path_template"),
                resultSet.getObject(
                        "response_status",
                        Integer.class),
                resultSet.getString("risk_level"),
                resultSet.getObject("duration_ms", Long.class),
                resultSet.getString("error_type"),
                resultSet.getString("error_summary"),
                resultSet.getString("subject_key_hash"),
                resultSet.getObject(
                        "created_at",
                        OffsetDateTime.class));
    }

    public record AccessLogQuery(
            int page,
            int size,
            String requestId,
            String traceId,
            Long apiKeyId,
            String pathTemplate,
            Integer responseStatus) {
    }

    public record AccessLogPageRecord(
            List<AccessLogRecord> items,
            long total) {
    }

    public record AccessLogRecord(
            Long id,
            String accessType,
            Long apiKeyId,
            Long channelId,
            Long agentId,
            Long knowledgeBaseId,
            Long conversationId,
            Long runId,
            String requestId,
            String traceId,
            String externalEventId,
            String idempotencyKey,
            String requestDigest,
            String httpMethod,
            String pathTemplate,
            Integer responseStatus,
            String riskLevel,
            Long durationMs,
            String errorType,
            String errorSummary,
            String subjectKeyHash,
            OffsetDateTime createdAt) {
    }
}
