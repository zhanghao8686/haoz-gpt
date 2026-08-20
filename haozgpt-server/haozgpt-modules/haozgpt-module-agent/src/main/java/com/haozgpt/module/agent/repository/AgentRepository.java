package com.haozgpt.module.agent.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AgentRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建 Agent 仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public AgentRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 查询全部 Agent 草稿。
     *
     * @return Agent 记录
     */
    public List<AgentRecord> findAllAgents() {
        return findAllAgents(null);
    }

    /**
     * 按 Agent 类型查询全部草稿。
     *
     * @param agentType Agent 类型，可为空
     * @return Agent 记录
     */
    public List<AgentRecord> findAllAgents(String agentType) {
        return jdbcClient.sql(
                        """
                        SELECT id, name, description, status, agent_type,
                               model_config_id,
                               system_prompt, draft_version, updated_at
                        FROM agent_definition
                        WHERE status = 'DRAFT'
                          AND (CAST(:agentType AS VARCHAR(16)) IS NULL
                               OR agent_type = CAST(:agentType AS VARCHAR(16)))
                        ORDER BY id DESC
                        """)
                .param("agentType", agentType)
                .query(this::mapAgent)
                .list();
    }

    /**
     * 按主键查询 Agent 草稿。
     *
     * @param agentId Agent 主键
     * @return Agent 记录
     */
    public Optional<AgentRecord> findAgent(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT id, name, description, status, agent_type,
                               model_config_id,
                               system_prompt, draft_version, updated_at
                        FROM agent_definition
                        WHERE id = :agentId
                        """)
                .param("agentId", agentId)
                .query(this::mapAgent)
                .optional();
    }

    /**
     * 锁定 Agent 定义行，串行处理发布和归档。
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
     * 创建 Agent 草稿并返回主键。
     *
     * @param agent Agent 记录
     * @return Agent 主键
     */
    public long createAgent(AgentRecord agent) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_definition (
                            name, description, status, agent_type, model_config_id,
                            system_prompt, draft_version
                        )
                        VALUES (
                            :name, :description, :status, :agentType, :modelConfigId,
                            :systemPrompt, :draftVersion
                        )
                        RETURNING id
                        """)
                .param("name", agent.name())
                .param("description", agent.description())
                .param("status", agent.status())
                .param("agentType", agent.agentType())
                .param("modelConfigId", agent.modelConfigId())
                .param("systemPrompt", agent.systemPrompt())
                .param("draftVersion", agent.draftVersion())
                .query(Long.class)
                .single();
    }

    /**
     * 更新 Agent 草稿基础配置。
     *
     * @param agent Agent 记录
     * @return 受影响记录数
     */
    public int updateAgent(AgentRecord agent) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_definition
                        SET name = :name,
                            description = :description,
                            model_config_id = :modelConfigId,
                            system_prompt = :systemPrompt,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :id
                        """)
                .param("id", agent.id())
                .param("name", agent.name())
                .param("description", agent.description())
                .param("modelConfigId", agent.modelConfigId())
                .param("systemPrompt", agent.systemPrompt())
                .update();
    }

    /**
     * 判断 Agent 是否仍有当前线上发布版本。
     *
     * @param agentId Agent 主键
     * @return 是否存在当前线上版本
     */
    public boolean hasCurrentPublication(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT EXISTS (
                            SELECT 1
                            FROM agent_publication
                            WHERE agent_id = :agentId
                              AND status = 'PUBLISHED'
                        )
                        """)
                .param("agentId", agentId)
                .query(Boolean.class)
                .single();
    }

    /**
     * 将未上线的 Agent 标记为归档。
     *
     * @param agentId Agent 主键
     * @return 是否归档成功
     */
    public boolean archiveAgent(long agentId) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_definition
                        SET status = 'ARCHIVED',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :agentId
                          AND status = 'DRAFT'
                        """)
                .param("agentId", agentId)
                .update() == 1;
    }

    /**
     * 替换 Agent 草稿允许使用的知识库。
     *
     * @param agentId Agent 主键
     * @param knowledgeBaseIds 知识库主键
     */
    public void replaceKnowledgeBaseIds(long agentId, Set<Long> knowledgeBaseIds) {
        jdbcClient.sql(
                        """
                        DELETE FROM agent_draft_knowledge_base
                        WHERE agent_id = :agentId
                        """)
                .param("agentId", agentId)
                .update();
        for (Long knowledgeBaseId : knowledgeBaseIds) {
            jdbcClient.sql(
                            """
                            INSERT INTO agent_draft_knowledge_base (agent_id, knowledge_base_id)
                            VALUES (:agentId, :knowledgeBaseId)
                            """)
                    .param("agentId", agentId)
                    .param("knowledgeBaseId", knowledgeBaseId)
                    .update();
        }
    }

    /**
     * 查询 Agent 草稿绑定的知识库主键。
     *
     * @param agentId Agent 主键
     * @return 知识库主键
     */
    public Set<Long> findKnowledgeBaseIds(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT knowledge_base_id
                        FROM agent_draft_knowledge_base
                        WHERE agent_id = :agentId
                        ORDER BY knowledge_base_id
                        """)
                .param("agentId", agentId)
                .query(Long.class)
                .set();
    }

    /**
     * 原子递增并返回 Agent 的下一个工作流草稿版本。
     *
     * @param agentId Agent 主键
     * @return 新草稿版本
     */
    public long reserveNextWorkflowVersion(long agentId) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_definition
                        SET draft_version = draft_version + 1,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :agentId
                        RETURNING draft_version
                        """)
                .param("agentId", agentId)
                .query(Long.class)
                .single();
    }

    /**
     * 保存一个不可覆盖的工作流草稿版本。
     *
     * @param agentId Agent 主键
     * @param version 草稿版本
     * @param schemaVersion JSON 结构版本
     * @param workflowJson 工作流 JSON
     */
    public void saveWorkflow(
            long agentId,
            long version,
            int schemaVersion,
            String workflowJson) {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_workflow_draft (
                            agent_id, version, schema_version, workflow_json
                        )
                        VALUES (
                            :agentId, :version, :schemaVersion, CAST(:workflowJson AS JSONB)
                        )
                        """)
                .param("agentId", agentId)
                .param("version", version)
                .param("schemaVersion", schemaVersion)
                .param("workflowJson", workflowJson)
                .update();
    }

    /**
     * 查询 Agent 最新工作流草稿。
     *
     * @param agentId Agent 主键
     * @return 最新工作流草稿
     */
    public Optional<WorkflowRecord> findLatestWorkflow(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT version, schema_version, workflow_json::text
                        FROM agent_workflow_draft
                        WHERE agent_id = :agentId
                        ORDER BY version DESC
                        LIMIT 1
                        """)
                .param("agentId", agentId)
                .query(this::mapWorkflow)
                .optional();
    }

    /**
     * 将查询行转换为 Agent 记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return Agent 记录
     * @throws SQLException 字段读取失败
     */
    private AgentRecord mapAgent(ResultSet resultSet, int rowNumber) throws SQLException {
        return new AgentRecord(
                resultSet.getLong("id"),
                resultSet.getString("name"),
                resultSet.getString("description"),
                resultSet.getString("status"),
                resultSet.getString("agent_type"),
                resultSet.getLong("model_config_id"),
                resultSet.getString("system_prompt"),
                resultSet.getLong("draft_version"),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 将查询行转换为工作流记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 工作流记录
     * @throws SQLException 字段读取失败
     */
    private WorkflowRecord mapWorkflow(ResultSet resultSet, int rowNumber) throws SQLException {
        return new WorkflowRecord(
                resultSet.getLong("version"),
                resultSet.getInt("schema_version"),
                resultSet.getString("workflow_json"));
    }

    public record AgentRecord(
            Long id,
            String name,
            String description,
            String status,
            String agentType,
            long modelConfigId,
            String systemPrompt,
            long draftVersion,
            OffsetDateTime updatedAt) {

        /**
         * 兼容旧测试和内部调用，旧记录按工作流 Agent 处理。
         *
         * @param id Agent 主键
         * @param name Agent 名称
         * @param description Agent 说明
         * @param status Agent 状态
         * @param modelConfigId 模型主键
         * @param systemPrompt 系统提示词
         * @param draftVersion 草稿版本
         * @param updatedAt 更新时间
         */
        public AgentRecord(
                Long id,
                String name,
                String description,
                String status,
                long modelConfigId,
                String systemPrompt,
                long draftVersion,
                OffsetDateTime updatedAt) {
            this(
                    id,
                    name,
                    description,
                    status,
                    "WORKFLOW",
                    modelConfigId,
                    systemPrompt,
                    draftVersion,
                    updatedAt);
        }
    }

    public record WorkflowRecord(
            long version,
            int schemaVersion,
            String workflowJson) {
    }
}
