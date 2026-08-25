package com.haozgpt.module.system.repository;

import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OpenApiIdempotencyRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建开放请求幂等仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public OpenApiIdempotencyRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 原子领取幂等键，已过期记录或同摘要失败记录允许被新请求复用。
     *
     * @param apiKeyId Key 主键
     * @param endpointCode 接口编码
     * @param idempotencyKey 幂等键
     * @param requestDigest 请求摘要
     * @param expiresAt 过期时间
     * @return 幂等记录和是否新领取
     */
    public IdempotencyClaim claim(
            long apiKeyId,
            String endpointCode,
            String idempotencyKey,
            String requestDigest,
            OffsetDateTime expiresAt) {
        Optional<IdempotencyRecord> reclaimed = jdbcClient.sql(
                        """
                        UPDATE sys_api_idempotency_record
                        SET request_digest = :requestDigest,
                            status = 'PROCESSING',
                            resource_type = NULL,
                            resource_id = NULL,
                            response_status = NULL,
                            response_summary = NULL,
                            expires_at = :expiresAt,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE api_key_id = :apiKeyId
                          AND endpoint_code = :endpointCode
                          AND idempotency_key = :idempotencyKey
                          AND (
                              expires_at <= CURRENT_TIMESTAMP
                              OR (
                                  status = 'FAILED'
                                  AND request_digest = :requestDigest
                              )
                          )
                        RETURNING id, api_key_id, endpoint_code,
                                  idempotency_key, request_digest, status,
                                  resource_type, resource_id, response_status,
                                  response_summary::text, expires_at
                        """)
                .param("apiKeyId", apiKeyId)
                .param("endpointCode", endpointCode)
                .param("idempotencyKey", idempotencyKey)
                .param("requestDigest", requestDigest)
                .param("expiresAt", expiresAt)
                .query(this::mapRecord)
                .optional();
        if (reclaimed.isPresent()) {
            return new IdempotencyClaim(reclaimed.get(), true);
        }

        Optional<IdempotencyRecord> inserted = jdbcClient.sql(
                        """
                        INSERT INTO sys_api_idempotency_record (
                            api_key_id, endpoint_code, idempotency_key,
                            request_digest, status, expires_at
                        )
                        VALUES (
                            :apiKeyId, :endpointCode, :idempotencyKey,
                            :requestDigest, 'PROCESSING', :expiresAt
                        )
                        ON CONFLICT (
                            api_key_id, endpoint_code, idempotency_key
                        ) DO NOTHING
                        RETURNING id, api_key_id, endpoint_code,
                                  idempotency_key, request_digest, status,
                                  resource_type, resource_id, response_status,
                                  response_summary::text, expires_at
                        """)
                .param("apiKeyId", apiKeyId)
                .param("endpointCode", endpointCode)
                .param("idempotencyKey", idempotencyKey)
                .param("requestDigest", requestDigest)
                .param("expiresAt", expiresAt)
                .query(this::mapRecord)
                .optional();
        if (inserted.isPresent()) {
            return new IdempotencyClaim(inserted.get(), true);
        }
        return new IdempotencyClaim(
                find(apiKeyId, endpointCode, idempotencyKey).orElseThrow(),
                false);
    }

    /**
     * 完成幂等记录。
     *
     * @param recordId 记录主键
     * @param status 最终状态
     * @param resourceType 资源类型
     * @param resourceId 资源标识
     * @param responseStatus HTTP 状态
     * @param responseSummaryJson 响应摘要 JSON
     * @return 是否更新成功
     */
    public boolean finish(
            long recordId,
            String status,
            String resourceType,
            String resourceId,
            int responseStatus,
            String responseSummaryJson) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_api_idempotency_record
                        SET status = :status,
                            resource_type = :resourceType,
                            resource_id = :resourceId,
                            response_status = :responseStatus,
                            response_summary = CAST(:responseSummary AS JSONB),
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :recordId
                          AND status = 'PROCESSING'
                        """)
                .param("recordId", recordId)
                .param("status", status)
                .param("resourceType", resourceType)
                .param("resourceId", resourceId)
                .param("responseStatus", responseStatus)
                .param("responseSummary", responseSummaryJson)
                .update() == 1;
    }

    /**
     * 查询指定幂等记录。
     *
     * @param apiKeyId Key 主键
     * @param endpointCode 接口编码
     * @param idempotencyKey 幂等键
     * @return 幂等记录
     */
    private Optional<IdempotencyRecord> find(
            long apiKeyId,
            String endpointCode,
            String idempotencyKey) {
        return jdbcClient.sql(
                        """
                        SELECT id, api_key_id, endpoint_code,
                               idempotency_key, request_digest, status,
                               resource_type, resource_id, response_status,
                               response_summary::text, expires_at
                        FROM sys_api_idempotency_record
                        WHERE api_key_id = :apiKeyId
                          AND endpoint_code = :endpointCode
                          AND idempotency_key = :idempotencyKey
                        """)
                .param("apiKeyId", apiKeyId)
                .param("endpointCode", endpointCode)
                .param("idempotencyKey", idempotencyKey)
                .query(this::mapRecord)
                .optional();
    }

    /**
     * 映射幂等记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 幂等记录
     */
    private IdempotencyRecord mapRecord(
            java.sql.ResultSet resultSet,
            int rowNumber) throws java.sql.SQLException {
        return new IdempotencyRecord(
                resultSet.getLong("id"),
                resultSet.getLong("api_key_id"),
                resultSet.getString("endpoint_code"),
                resultSet.getString("idempotency_key"),
                resultSet.getString("request_digest"),
                resultSet.getString("status"),
                resultSet.getString("resource_type"),
                resultSet.getString("resource_id"),
                resultSet.getObject("response_status", Integer.class),
                resultSet.getString("response_summary"),
                resultSet.getObject("expires_at", OffsetDateTime.class));
    }

    public record IdempotencyClaim(
            IdempotencyRecord record,
            boolean acquired) {
    }

    public record IdempotencyRecord(
            long id,
            long apiKeyId,
            String endpointCode,
            String idempotencyKey,
            String requestDigest,
            String status,
            String resourceType,
            String resourceId,
            Integer responseStatus,
            String responseSummaryJson,
            OffsetDateTime expiresAt) {
    }
}
