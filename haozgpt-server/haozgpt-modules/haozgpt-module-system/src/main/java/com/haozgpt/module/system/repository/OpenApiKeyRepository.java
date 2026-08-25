package com.haozgpt.module.system.repository;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.haozgpt.module.system.repository.mapper.OpenApiKeyMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OpenApiKeyRepository {

    private final OpenApiKeyMapper mapper;
    private final JdbcClient jdbcClient;

    /**
     * 创建平台 API Key 仓储。
     *
     * @param mapper API Key Mapper
     * @param jdbcClient JDBC 客户端
     */
    public OpenApiKeyRepository(
            OpenApiKeyMapper mapper,
            JdbcClient jdbcClient) {
        this.mapper = mapper;
        this.jdbcClient = jdbcClient;
    }

    /**
     * 分页查询平台 API Key。
     *
     * @param query 查询条件
     * @return Key 分页记录
     */
    public ApiKeyPageRecord findPage(ApiKeyQuery query) {
        QueryWrapper<OpenApiKeyEntity> wrapper = new QueryWrapper<>();
        if (query.keyword() != null) {
            wrapper.like("name", query.keyword());
        }
        if (query.status() != null) {
            wrapper.eq("status", query.status());
        }
        wrapper.orderByDesc("updated_at", "id");
        Page<OpenApiKeyEntity> page = mapper.selectPage(
                Page.of(query.page(), query.size()),
                wrapper);
        return new ApiKeyPageRecord(
                page.getRecords().stream().map(this::toRecord).toList(),
                page.getTotal());
    }

    /**
     * 按主键查询平台 API Key。
     *
     * @param apiKeyId Key 主键
     * @return Key 记录
     */
    public Optional<ApiKeyRecord> findById(long apiKeyId) {
        return Optional.ofNullable(mapper.selectById(apiKeyId))
                .map(this::toRecord);
    }

    /**
     * 按前缀查询认证候选 Key。
     *
     * @param prefix Key 前缀
     * @return 候选 Key
     */
    public List<ApiKeyRecord> findCandidatesByPrefix(String prefix) {
        QueryWrapper<OpenApiKeyEntity> wrapper = new QueryWrapper<>();
        wrapper.eq("key_prefix", prefix);
        return mapper.selectList(wrapper).stream().map(this::toRecord).toList();
    }

    /**
     * 创建平台 API Key。
     *
     * @param record 待保存 Key
     * @return 已保存 Key
     */
    public ApiKeyRecord create(ApiKeyRecord record) {
        OpenApiKeyEntity entity = toEntity(record);
        mapper.insert(entity);
        return findById(entity.id).orElseThrow();
    }

    /**
     * 更新平台 API Key 配置。
     *
     * @param record 待保存 Key
     * @return 是否更新成功
     */
    public boolean update(ApiKeyRecord record) {
        return mapper.updateById(toEntity(record)) == 1;
    }

    /**
     * 替换 Key 摘要，明文不会进入数据库。
     *
     * @param apiKeyId Key 主键
     * @param prefix 新前缀
     * @param digest 新摘要
     * @return 是否更新成功
     */
    public boolean replaceDigest(
            long apiKeyId,
            String prefix,
            String digest) {
        return jdbcClient.sql(
                        """
                        UPDATE sys_api_key
                        SET key_prefix = :prefix,
                            key_digest = :digest,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :apiKeyId
                          AND status <> 'REVOKED'
                        """)
                .param("apiKeyId", apiKeyId)
                .param("prefix", prefix)
                .param("digest", digest)
                .update() == 1;
    }

    /**
     * 撤销平台 Key，并同步撤销来源旧 Token。
     *
     * @param apiKeyId Key 主键
     * @return 是否撤销成功
     */
    public boolean revoke(long apiKeyId) {
        Optional<RevokedKeyReference> revoked = jdbcClient.sql(
                        """
                        UPDATE sys_api_key
                        SET status = 'REVOKED',
                            revoked_at = CURRENT_TIMESTAMP,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :apiKeyId
                          AND status <> 'REVOKED'
                        RETURNING id, legacy_agent_token_id
                        """)
                .param("apiKeyId", apiKeyId)
                .query((resultSet, rowNumber) -> new RevokedKeyReference(
                        resultSet.getLong("id"),
                        resultSet.getObject("legacy_agent_token_id", Long.class)))
                .optional();
        if (revoked.isEmpty()) {
            return false;
        }
        if (revoked.get().legacyAgentTokenId() != null) {
            jdbcClient.sql(
                            """
                            UPDATE agent_api_token
                            SET status = 'REVOKED',
                                revoked_at = CURRENT_TIMESTAMP
                            WHERE id = :legacyTokenId
                              AND status <> 'REVOKED'
                            """)
                    .param(
                            "legacyTokenId",
                            revoked.get().legacyAgentTokenId())
                    .update();
        }
        return true;
    }

    /**
     * 更新 Key 最近成功使用时间。
     *
     * @param apiKeyId Key 主键
     */
    public void updateLastUsedAt(long apiKeyId) {
        jdbcClient.sql(
                        """
                        UPDATE sys_api_key
                        SET last_used_at = CURRENT_TIMESTAMP,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :apiKeyId
                        """)
                .param("apiKeyId", apiKeyId)
                .update();
    }

    /**
     * 查询一个 Agent 对应的兼容平台 Key。
     *
     * @param agentId Agent 主键
     * @return Agent 平台 Key
     */
    public List<ApiKeyRecord> findAgentChatKeys(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT id, name, key_prefix, key_digest,
                               scopes::text, resource_scope::text,
                               rate_limit_per_minute, daily_quota,
                               ip_allowlist::text, status, expires_at,
                               last_used_at, legacy_agent_token_id,
                               created_by_user_id, created_at, updated_at,
                               revoked_at
                        FROM sys_api_key
                        WHERE scopes @> '["AGENT_CHAT"]'::JSONB
                          AND resource_scope -> 'agentIds'
                              @> CAST(:agentIds AS JSONB)
                        ORDER BY id DESC
                        """)
                .param("agentIds", "[" + agentId + "]")
                .query(this::mapRecord)
                .list();
    }

    /**
     * 查询 Key 是否授权指定 Agent。
     *
     * @param apiKeyId Key 主键
     * @param agentId Agent 主键
     * @return 是否匹配
     */
    public boolean belongsToAgent(long apiKeyId, long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT EXISTS (
                            SELECT 1
                            FROM sys_api_key
                            WHERE id = :apiKeyId
                              AND scopes @> '["AGENT_CHAT"]'::JSONB
                              AND resource_scope -> 'agentIds'
                                  @> CAST(:agentIds AS JSONB)
                        )
                        """)
                .param("apiKeyId", apiKeyId)
                .param("agentIds", "[" + agentId + "]")
                .query(Boolean.class)
                .single();
    }

    /**
     * 把 MyBatis 实体转换为仓储记录。
     *
     * @param entity Key 实体
     * @return Key 记录
     */
    private ApiKeyRecord toRecord(OpenApiKeyEntity entity) {
        return new ApiKeyRecord(
                entity.id,
                entity.name,
                entity.keyPrefix,
                entity.keyDigest,
                entity.scopes,
                entity.resourceScope,
                entity.rateLimitPerMinute,
                entity.dailyQuota,
                entity.ipAllowlist,
                entity.status,
                entity.expiresAt,
                entity.lastUsedAt,
                entity.legacyAgentTokenId,
                entity.createdByUserId,
                entity.createdAt,
                entity.updatedAt,
                entity.revokedAt);
    }

    /**
     * 把仓储记录转换为 MyBatis 实体。
     *
     * @param record Key 记录
     * @return Key 实体
     */
    private OpenApiKeyEntity toEntity(ApiKeyRecord record) {
        OpenApiKeyEntity entity = new OpenApiKeyEntity();
        entity.id = record.id();
        entity.name = record.name();
        entity.keyPrefix = record.keyPrefix();
        entity.keyDigest = record.keyDigest();
        entity.scopes = record.scopesJson();
        entity.resourceScope = record.resourceScopeJson();
        entity.rateLimitPerMinute = record.rateLimitPerMinute();
        entity.dailyQuota = record.dailyQuota();
        entity.ipAllowlist = record.ipAllowlistJson();
        entity.status = record.status();
        entity.expiresAt = record.expiresAt();
        entity.lastUsedAt = record.lastUsedAt();
        entity.legacyAgentTokenId = record.legacyAgentTokenId();
        entity.createdByUserId = record.createdByUserId();
        entity.createdAt = record.createdAt();
        entity.updatedAt = record.updatedAt();
        entity.revokedAt = record.revokedAt();
        return entity;
    }

    /**
     * 映射专用 JSONB 查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return Key 记录
     */
    private ApiKeyRecord mapRecord(
            java.sql.ResultSet resultSet,
            int rowNumber) throws java.sql.SQLException {
        return new ApiKeyRecord(
                resultSet.getLong("id"),
                resultSet.getString("name"),
                resultSet.getString("key_prefix"),
                resultSet.getString("key_digest"),
                resultSet.getString("scopes"),
                resultSet.getString("resource_scope"),
                resultSet.getObject("rate_limit_per_minute", Integer.class),
                resultSet.getObject("daily_quota", Integer.class),
                resultSet.getString("ip_allowlist"),
                resultSet.getString("status"),
                resultSet.getObject("expires_at", OffsetDateTime.class),
                resultSet.getObject("last_used_at", OffsetDateTime.class),
                resultSet.getObject("legacy_agent_token_id", Long.class),
                resultSet.getObject("created_by_user_id", Long.class),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class),
                resultSet.getObject("revoked_at", OffsetDateTime.class));
    }

    public record ApiKeyQuery(
            int page,
            int size,
            String keyword,
            String status) {
    }

    public record ApiKeyPageRecord(
            List<ApiKeyRecord> items,
            long total) {
    }

    private record RevokedKeyReference(
            long id,
            Long legacyAgentTokenId) {
    }

    public record ApiKeyRecord(
            Long id,
            String name,
            String keyPrefix,
            String keyDigest,
            String scopesJson,
            String resourceScopeJson,
            Integer rateLimitPerMinute,
            Integer dailyQuota,
            String ipAllowlistJson,
            String status,
            OffsetDateTime expiresAt,
            OffsetDateTime lastUsedAt,
            Long legacyAgentTokenId,
            Long createdByUserId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            OffsetDateTime revokedAt) {

        /**
         * 为仓储测试补充数据库生成的主键和时间。
         *
         * @param recordId Key 主键
         * @param created 创建时间
         * @param updated 更新时间
         * @return 带数据库标识的记录
         */
        public ApiKeyRecord withIdentity(
                long recordId,
                OffsetDateTime created,
                OffsetDateTime updated) {
            return new ApiKeyRecord(
                    recordId,
                    name,
                    keyPrefix,
                    keyDigest,
                    scopesJson,
                    resourceScopeJson,
                    rateLimitPerMinute,
                    dailyQuota,
                    ipAllowlistJson,
                    status,
                    expiresAt,
                    lastUsedAt,
                    legacyAgentTokenId,
                    createdByUserId,
                    created,
                    updated,
                    revokedAt);
        }
    }
}
