package com.haozgpt.module.agent.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Agent 意图路由仓储。
 */
@Repository
public class IntentRouteRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建意图路由仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public IntentRouteRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 查询一个 Agent 的全部意图路由。
     *
     * @param agentId Agent 主键
     * @return 按优先级排序的路由
     */
    public List<IntentRouteRecord> findByAgentId(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, intent_code, name, description,
                               recognition_mode, recognition_config::text,
                               target_type, target_config::text,
                               priority, enabled, default_route,
                               created_at, updated_at
                        FROM agent_intent_route
                        WHERE agent_id = :agentId
                        ORDER BY priority DESC, id
                        """)
                .param("agentId", agentId)
                .query(this::mapRoute)
                .list();
    }

    /**
     * 查询 Agent 下的一条路由。
     *
     * @param agentId Agent 主键
     * @param routeId 路由主键
     * @return 路由记录
     */
    public Optional<IntentRouteRecord> find(long agentId, long routeId) {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, intent_code, name, description,
                               recognition_mode, recognition_config::text,
                               target_type, target_config::text,
                               priority, enabled, default_route,
                               created_at, updated_at
                        FROM agent_intent_route
                        WHERE agent_id = :agentId
                          AND id = :routeId
                        """)
                .param("agentId", agentId)
                .param("routeId", routeId)
                .query(this::mapRoute)
                .optional();
    }

    /**
     * 创建意图路由。
     *
     * @param route 路由配置
     * @return 新路由
     */
    public IntentRouteRecord create(IntentRouteRecord route) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_intent_route (
                            agent_id, intent_code, name, description,
                            recognition_mode, recognition_config,
                            target_type, target_config,
                            priority, enabled, default_route
                        )
                        VALUES (
                            :agentId, :intentCode, :name, :description,
                            :recognitionMode, CAST(:recognitionConfig AS JSONB),
                            :targetType, CAST(:targetConfig AS JSONB),
                            :priority, :enabled, :defaultRoute
                        )
                        RETURNING id, agent_id, intent_code, name, description,
                                  recognition_mode, recognition_config::text,
                                  target_type, target_config::text,
                                  priority, enabled, default_route,
                                  created_at, updated_at
                        """)
                .param("agentId", route.agentId())
                .param("intentCode", route.intentCode())
                .param("name", route.name())
                .param("description", route.description())
                .param("recognitionMode", route.recognitionMode())
                .param("recognitionConfig", route.recognitionConfigJson())
                .param("targetType", route.targetType())
                .param("targetConfig", route.targetConfigJson())
                .param("priority", route.priority())
                .param("enabled", route.enabled())
                .param("defaultRoute", route.defaultRoute())
                .query(this::mapRoute)
                .single();
    }

    /**
     * 更新 Agent 下的一条意图路由。
     *
     * @param route 路由配置
     * @return 更新后的路由
     */
    public Optional<IntentRouteRecord> update(IntentRouteRecord route) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_intent_route
                        SET intent_code = :intentCode,
                            name = :name,
                            description = :description,
                            recognition_mode = :recognitionMode,
                            recognition_config = CAST(:recognitionConfig AS JSONB),
                            target_type = :targetType,
                            target_config = CAST(:targetConfig AS JSONB),
                            priority = :priority,
                            enabled = :enabled,
                            default_route = :defaultRoute,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE agent_id = :agentId
                          AND id = :routeId
                        RETURNING id, agent_id, intent_code, name, description,
                                  recognition_mode, recognition_config::text,
                                  target_type, target_config::text,
                                  priority, enabled, default_route,
                                  created_at, updated_at
                        """)
                .param("routeId", route.id())
                .param("agentId", route.agentId())
                .param("intentCode", route.intentCode())
                .param("name", route.name())
                .param("description", route.description())
                .param("recognitionMode", route.recognitionMode())
                .param("recognitionConfig", route.recognitionConfigJson())
                .param("targetType", route.targetType())
                .param("targetConfig", route.targetConfigJson())
                .param("priority", route.priority())
                .param("enabled", route.enabled())
                .param("defaultRoute", route.defaultRoute())
                .query(this::mapRoute)
                .optional();
    }

    /**
     * 删除 Agent 下的一条意图路由。
     *
     * @param agentId Agent 主键
     * @param routeId 路由主键
     * @return 是否删除
     */
    public boolean delete(long agentId, long routeId) {
        return jdbcClient.sql(
                        """
                        DELETE FROM agent_intent_route
                        WHERE agent_id = :agentId
                          AND id = :routeId
                        """)
                .param("agentId", agentId)
                .param("routeId", routeId)
                .update() == 1;
    }

    /**
     * 将查询行转换为路由记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 路由记录
     * @throws SQLException 字段读取失败
     */
    private IntentRouteRecord mapRoute(ResultSet resultSet, int rowNumber) throws SQLException {
        return new IntentRouteRecord(
                resultSet.getLong("id"),
                resultSet.getLong("agent_id"),
                resultSet.getString("intent_code"),
                resultSet.getString("name"),
                resultSet.getString("description"),
                resultSet.getString("recognition_mode"),
                resultSet.getString("recognition_config"),
                resultSet.getString("target_type"),
                resultSet.getString("target_config"),
                resultSet.getInt("priority"),
                resultSet.getBoolean("enabled"),
                resultSet.getBoolean("default_route"),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 意图路由持久化记录。
     *
     * @param id 路由主键
     * @param agentId Agent 主键
     * @param intentCode 意图编码
     * @param name 意图名称
     * @param description 意图说明
     * @param recognitionMode 识别方式
     * @param recognitionConfigJson 识别配置 JSON
     * @param targetType 目标类型
     * @param targetConfigJson 目标配置 JSON
     * @param priority 优先级
     * @param enabled 是否启用
     * @param defaultRoute 是否默认路由
     * @param createdAt 创建时间
     * @param updatedAt 更新时间
     */
    public record IntentRouteRecord(
            Long id,
            long agentId,
            String intentCode,
            String name,
            String description,
            String recognitionMode,
            String recognitionConfigJson,
            String targetType,
            String targetConfigJson,
            int priority,
            boolean enabled,
            boolean defaultRoute,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }
}
