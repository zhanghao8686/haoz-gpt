package com.haozgpt.module.agent.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PublicationRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建发布仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public PublicationRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 锁定 Agent，串行计算同一 Agent 的发布版本号。
     *
     * @param agentId Agent 主键
     */
    public void lockAgent(long agentId) {
        jdbcClient.sql(
                        """
                        SELECT id
                        FROM agent_definition
                        WHERE id = :agentId
                        FOR UPDATE
                        """)
                .param("agentId", agentId)
                .query(Long.class)
                .optional();
    }

    /**
     * 查询 Agent 的下一个发布版本号。
     *
     * @param agentId Agent 主键
     * @return 下一个版本号
     */
    public long nextVersionNo(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT COALESCE(MAX(version_no), 0) + 1
                        FROM agent_publication
                        WHERE agent_id = :agentId
                        """)
                .param("agentId", agentId)
                .query(Long.class)
                .single();
    }

    /**
     * 将旧线上版本置为历史版本并写入新的当前版本。
     *
     * @param agentId Agent 主键
     * @param versionNo 发布版本号
     * @param draftWorkflowVersion 来源草稿版本
     * @param schemaVersion 工作流结构版本
     * @param snapshotJson 运行快照 JSON
     * @return 新发布记录
     */
    public PublicationRecord createPublication(
            long agentId,
            long versionNo,
            long draftWorkflowVersion,
            int schemaVersion,
            String snapshotJson) {
        jdbcClient.sql(
                        """
                        UPDATE agent_publication
                        SET status = 'SUPERSEDED',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE agent_id = :agentId
                          AND status = 'PUBLISHED'
                        """)
                .param("agentId", agentId)
                .update();
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_publication (
                            agent_id, version_no, draft_workflow_version,
                            schema_version, snapshot_json, status
                        )
                        VALUES (
                            :agentId, :versionNo, :draftWorkflowVersion,
                            :schemaVersion, CAST(:snapshotJson AS JSONB), 'PUBLISHED'
                        )
                        RETURNING id, agent_id, version_no, draft_workflow_version,
                                  schema_version, snapshot_json::text, status, published_at
                        """)
                .param("agentId", agentId)
                .param("versionNo", versionNo)
                .param("draftWorkflowVersion", draftWorkflowVersion)
                .param("schemaVersion", schemaVersion)
                .param("snapshotJson", snapshotJson)
                .query(this::mapPublication)
                .single();
    }

    /**
     * 查询 Agent 当前线上发布版本。
     *
     * @param agentId Agent 主键
     * @return 当前发布记录
     */
    public Optional<PublicationRecord> findCurrentPublication(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, version_no, draft_workflow_version,
                               schema_version, snapshot_json::text, status, published_at
                        FROM agent_publication
                        WHERE agent_id = :agentId
                          AND status = 'PUBLISHED'
                        """)
                .param("agentId", agentId)
                .query(this::mapPublication)
                .optional();
    }

    /**
     * 查询全部当前线上发布版本。
     *
     * @return 当前线上发布记录
     */
    public List<PublicationRecord> findCurrentPublications() {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, version_no, draft_workflow_version,
                               schema_version, snapshot_json::text, status, published_at
                        FROM agent_publication
                        WHERE status = 'PUBLISHED'
                        ORDER BY published_at DESC, id DESC
                        """)
                .query(this::mapPublication)
                .list();
    }

    /**
     * 将 Agent 当前线上发布版本置为下线。
     *
     * @param agentId Agent 主键
     * @return 是否下线成功
     */
    public boolean offlineCurrentPublication(long agentId) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_publication
                        SET status = 'OFFLINE',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE agent_id = :agentId
                          AND status = 'PUBLISHED'
                        """)
                .param("agentId", agentId)
                .update() == 1;
    }

    /**
     * 按 Agent 和版本号查询不可变发布记录。
     *
     * @param agentId Agent 主键
     * @param versionNo 发布版本号
     * @return 发布记录
     */
    public Optional<PublicationRecord> findPublication(
            long agentId,
            long versionNo) {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, version_no, draft_workflow_version,
                               schema_version, snapshot_json::text, status, published_at
                        FROM agent_publication
                        WHERE agent_id = :agentId
                          AND version_no = :versionNo
                        """)
                .param("agentId", agentId)
                .param("versionNo", versionNo)
                .query(this::mapPublication)
                .optional();
    }

    /**
     * 创建 API Token 摘要记录。
     *
     * @param agentId Agent 主键
     * @param name Token 名称
     * @param tokenPrefix Token 前缀
     * @param tokenDigest Token 摘要
     * @return Token 记录
     */
    public ApiTokenRecord createApiToken(
            long agentId,
            String name,
            String tokenPrefix,
            String tokenDigest) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_api_token (
                            agent_id, name, token_prefix, token_digest, status
                        )
                        VALUES (
                            :agentId, :name, :tokenPrefix, :tokenDigest, 'ACTIVE'
                        )
                        RETURNING id, agent_id, name, token_prefix, token_digest,
                                  status, created_at, revoked_at
                        """)
                .param("agentId", agentId)
                .param("name", name)
                .param("tokenPrefix", tokenPrefix)
                .param("tokenDigest", tokenDigest)
                .query(this::mapApiToken)
                .single();
    }

    /**
     * 查询 Agent 的全部 API Token 管理记录。
     *
     * @param agentId Agent 主键
     * @return Token 记录
     */
    public List<ApiTokenRecord> findApiTokens(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, name, token_prefix, token_digest,
                               status, created_at, revoked_at
                        FROM agent_api_token
                        WHERE agent_id = :agentId
                        ORDER BY id DESC
                        """)
                .param("agentId", agentId)
                .query(this::mapApiToken)
                .list();
    }

    /**
     * 按安全摘要查询有效 Token。
     *
     * @param tokenDigest Token 摘要
     * @return 有效 Token
     */
    public Optional<ApiTokenRecord> findActiveTokenByDigest(String tokenDigest) {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, name, token_prefix, token_digest,
                               status, created_at, revoked_at
                        FROM agent_api_token
                        WHERE token_digest = :tokenDigest
                          AND status = 'ACTIVE'
                        """)
                .param("tokenDigest", tokenDigest)
                .query(this::mapApiToken)
                .optional();
    }

    /**
     * 撤销一个 Agent API Token。
     *
     * @param agentId Agent 主键
     * @param tokenId Token 主键
     * @return 是否撤销成功
     */
    public boolean revokeApiToken(long agentId, long tokenId) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_api_token
                        SET status = 'REVOKED',
                            revoked_at = CURRENT_TIMESTAMP
                        WHERE id = :tokenId
                          AND agent_id = :agentId
                          AND status = 'ACTIVE'
                        """)
                .param("agentId", agentId)
                .param("tokenId", tokenId)
                .update() == 1;
    }

    /**
     * 将查询行转换为发布记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 发布记录
     * @throws SQLException 字段读取失败
     */
    private PublicationRecord mapPublication(ResultSet resultSet, int rowNumber)
            throws SQLException {
        return new PublicationRecord(
                resultSet.getLong("id"),
                resultSet.getLong("agent_id"),
                resultSet.getLong("version_no"),
                resultSet.getLong("draft_workflow_version"),
                resultSet.getInt("schema_version"),
                resultSet.getString("snapshot_json"),
                resultSet.getString("status"),
                instant(resultSet, "published_at"));
    }

    /**
     * 将查询行转换为 API Token 记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return Token 记录
     * @throws SQLException 字段读取失败
     */
    private ApiTokenRecord mapApiToken(ResultSet resultSet, int rowNumber)
            throws SQLException {
        return new ApiTokenRecord(
                resultSet.getLong("id"),
                resultSet.getLong("agent_id"),
                resultSet.getString("name"),
                resultSet.getString("token_prefix"),
                resultSet.getString("token_digest"),
                resultSet.getString("status"),
                instant(resultSet, "created_at"),
                instant(resultSet, "revoked_at"));
    }

    /**
     * 将 PostgreSQL 带时区时间转换为 Instant。
     *
     * @param resultSet 查询结果
     * @param columnName 字段名
     * @return 时间或空值
     * @throws SQLException 字段读取失败
     */
    private Instant instant(ResultSet resultSet, String columnName) throws SQLException {
        OffsetDateTime value = resultSet.getObject(columnName, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    public record PublicationRecord(
            long id,
            long agentId,
            long versionNo,
            long draftWorkflowVersion,
            int schemaVersion,
            String snapshotJson,
            String status,
            Instant publishedAt) {
    }

    public record ApiTokenRecord(
            long id,
            long agentId,
            String name,
            String tokenPrefix,
            String tokenDigest,
            String status,
            Instant createdAt,
            Instant revokedAt) {
    }
}
