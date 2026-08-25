package com.haozgpt.module.system.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 外部服务配置和引用影响仓储。
 */
@Repository
public class ExternalServiceConfigurationRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建外部服务配置仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public ExternalServiceConfigurationRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 查询全部或指定类型的配置。
     *
     * @param serviceType 可选服务类型
     * @return 外部服务配置
     */
    public List<ExternalServiceRecord> findAll(String serviceType) {
        String condition = serviceType == null ? "" : "WHERE service_type = :serviceType";
        JdbcClient.StatementSpec statement = jdbcClient.sql("""
                SELECT id, name, service_type, provider_code, base_url,
                       encrypted_credential, config_schema_version,
                       config_json::text, status, test_status, last_tested_at,
                       error_summary, created_by_user_id, created_at, updated_at
                FROM sys_external_service_config
                %s
                ORDER BY service_type, updated_at DESC, id DESC
                """.formatted(condition));
        if (serviceType != null) {
            statement = statement.param("serviceType", serviceType);
        }
        return statement.query(this::mapRecord).list();
    }

    /**
     * 查询指定类型下已启用的配置。
     *
     * @param serviceType 服务类型
     * @return 已启用配置
     */
    public List<ExternalServiceRecord> findEnabled(String serviceType) {
        return jdbcClient.sql("""
                        SELECT id, name, service_type, provider_code, base_url,
                               encrypted_credential, config_schema_version,
                               config_json::text, status, test_status, last_tested_at,
                               error_summary, created_by_user_id, created_at, updated_at
                        FROM sys_external_service_config
                        WHERE service_type = :serviceType
                          AND status = 'ENABLED'
                        ORDER BY updated_at DESC, id DESC
                        """)
                .param("serviceType", serviceType)
                .query(this::mapRecord)
                .list();
    }

    /**
     * 按主键查询配置。
     *
     * @param configurationId 配置主键
     * @return 外部服务配置
     */
    public Optional<ExternalServiceRecord> findById(long configurationId) {
        return jdbcClient.sql("""
                        SELECT id, name, service_type, provider_code, base_url,
                               encrypted_credential, config_schema_version,
                               config_json::text, status, test_status, last_tested_at,
                               error_summary, created_by_user_id, created_at, updated_at
                        FROM sys_external_service_config
                        WHERE id = :configurationId
                        """)
                .param("configurationId", configurationId)
                .query(this::mapRecord)
                .optional();
    }

    /**
     * 创建一份外部服务配置。
     *
     * @param record 待创建配置
     * @return 已创建配置
     */
    public ExternalServiceRecord create(ExternalServiceRecord record) {
        long configurationId = jdbcClient.sql("""
                        INSERT INTO sys_external_service_config (
                            name, service_type, provider_code, base_url,
                            encrypted_credential, config_schema_version,
                            config_json, status, created_by_user_id
                        )
                        VALUES (
                            :name, :serviceType, :providerCode, :baseUrl,
                            :encryptedCredential, :configSchemaVersion,
                            CAST(:configJson AS JSONB), 'DISABLED', :createdByUserId
                        )
                        RETURNING id
                        """)
                .param("name", record.name())
                .param("serviceType", record.serviceType())
                .param("providerCode", record.providerCode())
                .param("baseUrl", record.baseUrl())
                .param("encryptedCredential", record.encryptedCredential())
                .param("configSchemaVersion", record.configSchemaVersion())
                .param("configJson", record.configJson())
                .param("createdByUserId", record.createdByUserId())
                .query(Long.class)
                .single();
        return findById(configurationId).orElseThrow();
    }

    /**
     * 更新外部服务的连接和非敏感配置。
     *
     * @param record 待更新配置
     * @param resetTestStatus 是否重置自检状态
     * @return 已更新配置
     */
    public ExternalServiceRecord update(
            ExternalServiceRecord record,
            boolean resetTestStatus) {
        jdbcClient.sql("""
                        UPDATE sys_external_service_config
                        SET name = :name,
                            provider_code = :providerCode,
                            base_url = :baseUrl,
                            encrypted_credential = :encryptedCredential,
                            config_schema_version = :configSchemaVersion,
                            config_json = CAST(:configJson AS JSONB),
                            status = CASE
                                WHEN :resetTestStatus THEN 'DISABLED'
                                ELSE status
                            END,
                            test_status = CASE
                                WHEN :resetTestStatus THEN 'UNTESTED'
                                ELSE test_status
                            END,
                            last_tested_at = CASE
                                WHEN :resetTestStatus THEN NULL
                                ELSE last_tested_at
                            END,
                            error_summary = CASE
                                WHEN :resetTestStatus THEN NULL
                                ELSE error_summary
                            END,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :configurationId
                        """)
                .param("configurationId", record.id())
                .param("name", record.name())
                .param("providerCode", record.providerCode())
                .param("baseUrl", record.baseUrl())
                .param("encryptedCredential", record.encryptedCredential())
                .param("configSchemaVersion", record.configSchemaVersion())
                .param("configJson", record.configJson())
                .param("resetTestStatus", resetTestStatus)
                .update();
        return findById(record.id()).orElseThrow();
    }

    /**
     * 按固定顺序锁定同类型配置，串行化同类型启用操作。
     *
     * @param serviceType 服务类型
     */
    public void lockServiceType(String serviceType) {
        jdbcClient.sql("""
                        SELECT id
                        FROM sys_external_service_config
                        WHERE service_type = :serviceType
                        ORDER BY id
                        FOR UPDATE
                        """)
                .param("serviceType", serviceType)
                .query(Long.class)
                .list();
    }

    /**
     * 更新配置启停状态。
     *
     * @param configurationId 配置主键
     * @param status 目标状态
     * @return 已更新配置
     */
    public ExternalServiceRecord updateStatus(long configurationId, String status) {
        jdbcClient.sql("""
                        UPDATE sys_external_service_config
                        SET status = :status,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :configurationId
                        """)
                .param("configurationId", configurationId)
                .param("status", status)
                .update();
        return findById(configurationId).orElseThrow();
    }

    /**
     * 保存一次脱敏自检结果。
     *
     * @param configurationId 配置主键
     * @param expectedUpdatedAt 读取配置时的更新时间
     * @param testStatus 自检状态
     * @param testedAt 自检时间
     * @param errorSummary 脱敏错误摘要
     * @return CAS 成功后的配置
     */
    public Optional<ExternalServiceRecord> updateTestResult(
            long configurationId,
            Instant expectedUpdatedAt,
            String testStatus,
            Instant testedAt,
            String errorSummary) {
        return jdbcClient.sql("""
                        UPDATE sys_external_service_config
                        SET test_status = :testStatus,
                            last_tested_at = :testedAt,
                            error_summary = :errorSummary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :configurationId
                          AND updated_at = :expectedUpdatedAt
                        RETURNING id, name, service_type, provider_code,
                                  base_url, encrypted_credential,
                                  config_schema_version, config_json::text,
                                  status, test_status, last_tested_at,
                                  error_summary, created_by_user_id,
                                  created_at, updated_at
                        """)
                .param("configurationId", configurationId)
                .param(
                        "expectedUpdatedAt",
                        expectedUpdatedAt.atOffset(
                                java.time.ZoneOffset.UTC))
                .param("testStatus", testStatus)
                .param("testedAt", testedAt.atOffset(java.time.ZoneOffset.UTC))
                .param("errorSummary", errorSummary)
                .query(this::mapRecord)
                .optional();
    }

    /**
     * 统计配置停用时会影响的固定引用。
     *
     * @param configurationId 配置主键
     * @return 引用影响数量
     */
    public UsageImpact findUsageImpact(long configurationId) {
        return jdbcClient.sql("""
                        SELECT
                            (SELECT COUNT(*)
                             FROM knowledge_import_batch
                             WHERE parser_service_config_id = :configurationId)
                                AS import_batch_count,
                            (SELECT COUNT(*)
                             FROM knowledge_document
                             WHERE parser_service_config_id = :configurationId)
                                AS document_count,
                            (SELECT COUNT(*)
                             FROM agent_message_attachment
                             WHERE external_service_config_id = :configurationId)
                                AS attachment_count
                        """)
                .param("configurationId", configurationId)
                .query((resultSet, rowNumber) -> new UsageImpact(
                        resultSet.getLong("import_batch_count"),
                        resultSet.getLong("document_count"),
                        resultSet.getLong("attachment_count")))
                .single();
    }

    /**
     * 将数据库行映射为外部服务配置。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 外部服务配置
     */
    private ExternalServiceRecord mapRecord(ResultSet resultSet, int rowNumber)
            throws SQLException {
        return new ExternalServiceRecord(
                resultSet.getLong("id"),
                resultSet.getString("name"),
                resultSet.getString("service_type"),
                resultSet.getString("provider_code"),
                resultSet.getString("base_url"),
                resultSet.getString("encrypted_credential"),
                resultSet.getInt("config_schema_version"),
                resultSet.getString("config_json"),
                resultSet.getString("status"),
                resultSet.getString("test_status"),
                readInstant(resultSet, "last_tested_at"),
                resultSet.getString("error_summary"),
                resultSet.getLong("created_by_user_id"),
                readInstant(resultSet, "created_at"),
                readInstant(resultSet, "updated_at"));
    }

    /**
     * 读取可空数据库时间。
     *
     * @param resultSet 查询结果
     * @param columnName 列名
     * @return 时间
     */
    private Instant readInstant(ResultSet resultSet, String columnName)
            throws SQLException {
        OffsetDateTime value = resultSet.getObject(columnName, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    public record ExternalServiceRecord(
            Long id,
            String name,
            String serviceType,
            String providerCode,
            String baseUrl,
            String encryptedCredential,
            int configSchemaVersion,
            String configJson,
            String status,
            String testStatus,
            Instant lastTestedAt,
            String errorSummary,
            long createdByUserId,
            Instant createdAt,
            Instant updatedAt) {
    }

    public record UsageImpact(
            long importBatchCount,
            long documentCount,
            long attachmentCount) {
    }
}
