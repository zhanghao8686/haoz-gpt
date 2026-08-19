package com.haozgpt.module.system.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ModelConfigurationRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建模型配置仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public ModelConfigurationRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 创建模型供应商并返回主键。
     *
     * @param provider 待保存供应商
     * @return 供应商主键
     */
    public long createProvider(ProviderRecord provider) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_ai_provider (
                            name, provider_type, base_url, encrypted_api_key, extension_config, status
                        )
                        VALUES (
                            :name, :providerType, :baseUrl, :encryptedApiKey,
                            CAST(:extensionConfig AS JSONB), :status
                        )
                        RETURNING id
                        """)
                .param("name", provider.name())
                .param("providerType", provider.providerType())
                .param("baseUrl", provider.baseUrl())
                .param("encryptedApiKey", provider.encryptedApiKey())
                .param("extensionConfig", provider.extensionConfig())
                .param("status", provider.status())
                .query(Long.class)
                .single();
    }

    /**
     * 更新模型供应商。
     *
     * @param provider 待保存供应商
     * @return 受影响记录数
     */
    public int updateProvider(ProviderRecord provider) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_ai_provider
                        SET name = :name,
                            provider_type = :providerType,
                            base_url = :baseUrl,
                            encrypted_api_key = :encryptedApiKey,
                            extension_config = CAST(:extensionConfig AS JSONB),
                            status = :status,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :id
                        """)
                .param("id", provider.id())
                .param("name", provider.name())
                .param("providerType", provider.providerType())
                .param("baseUrl", provider.baseUrl())
                .param("encryptedApiKey", provider.encryptedApiKey())
                .param("extensionConfig", provider.extensionConfig())
                .param("status", provider.status())
                .update();
    }

    /**
     * 查询全部模型供应商。
     *
     * @return 供应商列表
     */
    public List<ProviderRecord> findAllProviders() {
        return jdbcClient.sql(
                        """
                        SELECT id, name, provider_type, base_url, encrypted_api_key,
                               extension_config::text, status
                        FROM sys_ai_provider
                        ORDER BY id
                        """)
                .query(this::mapProvider)
                .list();
    }

    /**
     * 按主键查询模型供应商。
     *
     * @param providerId 供应商主键
     * @return 模型供应商
     */
    public Optional<ProviderRecord> findProvider(long providerId) {
        return jdbcClient.sql(
                        """
                        SELECT id, name, provider_type, base_url, encrypted_api_key,
                               extension_config::text, status
                        FROM sys_ai_provider
                        WHERE id = :providerId
                        """)
                .param("providerId", providerId)
                .query(this::mapProvider)
                .optional();
    }

    /**
     * 创建模型配置并返回主键。
     *
     * @param model 待保存模型
     * @return 模型配置主键
     */
    public long createModel(ModelRecord model) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name,
                            embedding_dimension, endpoint_override, status
                        )
                        VALUES (
                            :providerId, :name, :capability, :modelName,
                            :embeddingDimension, :endpointOverride, :status
                        )
                        RETURNING id
                        """)
                .param("providerId", model.providerId())
                .param("name", model.name())
                .param("capability", model.capability())
                .param("modelName", model.modelName())
                .param("embeddingDimension", model.embeddingDimension())
                .param("endpointOverride", model.endpointOverride())
                .param("status", model.status())
                .query(Long.class)
                .single();
    }

    /**
     * 更新模型配置。
     *
     * @param model 待保存模型
     * @return 受影响记录数
     */
    public int updateModel(ModelRecord model) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_model_config
                        SET name = :name,
                            capability = :capability,
                            model_name = :modelName,
                            embedding_dimension = :embeddingDimension,
                            endpoint_override = :endpointOverride,
                            status = :status,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :id
                        """)
                .param("id", model.id())
                .param("name", model.name())
                .param("capability", model.capability())
                .param("modelName", model.modelName())
                .param("embeddingDimension", model.embeddingDimension())
                .param("endpointOverride", model.endpointOverride())
                .param("status", model.status())
                .update();
    }

    /**
     * 查询供应商下的模型配置。
     *
     * @param providerId 供应商主键
     * @return 模型配置列表
     */
    public List<ModelRecord> findModelsByProvider(long providerId) {
        return jdbcClient.sql(
                        """
                        SELECT id, provider_id, name, capability, model_name,
                               embedding_dimension, endpoint_override, status
                        FROM sys_model_config
                        WHERE provider_id = :providerId
                        ORDER BY id
                        """)
                .param("providerId", providerId)
                .query(this::mapModel)
                .list();
    }

    /**
     * 按主键查询模型配置。
     *
     * @param modelId 模型配置主键
     * @return 模型配置
     */
    public Optional<ModelRecord> findModel(long modelId) {
        return jdbcClient.sql(
                        """
                        SELECT id, provider_id, name, capability, model_name,
                               embedding_dimension, endpoint_override, status
                        FROM sys_model_config
                        WHERE id = :modelId
                        """)
                .param("modelId", modelId)
                .query(this::mapModel)
                .optional();
    }

    /**
     * 映射模型供应商查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 模型供应商
     */
    private ProviderRecord mapProvider(ResultSet resultSet, int rowNumber) throws SQLException {
        return new ProviderRecord(
                resultSet.getLong("id"),
                resultSet.getString("name"),
                resultSet.getString("provider_type"),
                resultSet.getString("base_url"),
                resultSet.getString("encrypted_api_key"),
                resultSet.getString("extension_config"),
                resultSet.getString("status"));
    }

    /**
     * 映射模型配置查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 模型配置
     */
    private ModelRecord mapModel(ResultSet resultSet, int rowNumber) throws SQLException {
        Integer embeddingDimension =
                resultSet.getObject("embedding_dimension", Integer.class);
        return new ModelRecord(
                resultSet.getLong("id"),
                resultSet.getLong("provider_id"),
                resultSet.getString("name"),
                resultSet.getString("capability"),
                resultSet.getString("model_name"),
                embeddingDimension,
                resultSet.getString("endpoint_override"),
                resultSet.getString("status"));
    }

    public record ProviderRecord(
            Long id,
            String name,
            String providerType,
            String baseUrl,
            String encryptedApiKey,
            String extensionConfig,
            String status) {
    }

    public record ModelRecord(
            Long id,
            long providerId,
            String name,
            String capability,
            String modelName,
            Integer embeddingDimension,
            String endpointOverride,
            String status) {
    }
}
