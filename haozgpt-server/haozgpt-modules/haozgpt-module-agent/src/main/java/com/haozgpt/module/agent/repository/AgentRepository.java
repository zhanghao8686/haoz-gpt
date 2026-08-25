package com.haozgpt.module.agent.repository;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.haozgpt.module.agent.repository.mapper.AgentDefinitionMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AgentRepository {

    private final JdbcClient jdbcClient;
    private final AgentDefinitionMapper agentDefinitionMapper;

    /**
     * 创建 Agent 仓储。
     *
     * @param jdbcClient JDBC 客户端
     * @param agentDefinitionMapper Agent 管理 Mapper
     */
    @Autowired
    public AgentRepository(
            JdbcClient jdbcClient,
            AgentDefinitionMapper agentDefinitionMapper) {
        this.jdbcClient = jdbcClient;
        this.agentDefinitionMapper = agentDefinitionMapper;
    }

    /**
     * 创建不使用管理分页的测试仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    AgentRepository(JdbcClient jdbcClient) {
        this(jdbcClient, null);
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
                        SELECT id, name, description, status, agent_type, enabled,
                               avatar_storage_type, avatar_bucket, avatar_object_key,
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
     * 查询当前配置完整的 Agent 头像对象引用。
     *
     * @return Agent 头像对象引用
     */
    public List<AgentAvatarStorageReference> findAvatarStorageReferences() {
        return jdbcClient.sql(
                        """
                        SELECT id, avatar_storage_type,
                               avatar_bucket, avatar_object_key
                        FROM agent_definition
                        WHERE avatar_storage_type = 'MINIO'
                          AND BTRIM(avatar_bucket) <> ''
                          AND BTRIM(avatar_object_key) <> ''
                        ORDER BY id
                        """)
                .query((resultSet, rowNumber) ->
                        new AgentAvatarStorageReference(
                                resultSet.getLong("id"),
                                resultSet.getString(
                                        "avatar_storage_type"),
                                resultSet.getString("avatar_bucket"),
                                resultSet.getString("avatar_object_key")))
                .list();
    }

    /**
     * 按管理筛选条件分页查询 Agent。
     *
     * @param query 分页筛选条件
     * @return Agent 分页记录
     */
    public AgentPageRecord findAgentPage(AgentPageQuery query) {
        Page<AgentRecord> page =
                new Page<>(query.offset() / query.limit() + 1L, query.limit());
        IPage<AgentRecord> result = agentDefinitionMapper.selectManagementPage(
                page,
                query.keyword(),
                query.agentType(),
                query.enabled(),
                query.status(),
                query.updatedFrom(),
                query.updatedTo());
        return new AgentPageRecord(result.getRecords(), result.getTotal());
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
                        SELECT id, name, description, status, agent_type, enabled,
                               avatar_storage_type, avatar_bucket, avatar_object_key,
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
                            name, description, status, agent_type, enabled,
                            avatar_storage_type, avatar_bucket, avatar_object_key,
                            model_config_id, system_prompt, draft_version
                        )
                        VALUES (
                            :name, :description, :status, :agentType, :enabled,
                            :avatarStorageType, :avatarBucket, :avatarObjectKey,
                            :modelConfigId, :systemPrompt, :draftVersion
                        )
                        RETURNING id
                        """)
                .param("name", agent.name())
                .param("description", agent.description())
                .param("status", agent.status())
                .param("agentType", agent.agentType())
                .param("enabled", agent.enabled())
                .param("avatarStorageType", agent.avatarStorageType())
                .param("avatarBucket", agent.avatarBucket())
                .param("avatarObjectKey", agent.avatarObjectKey())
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
                            avatar_storage_type = :avatarStorageType,
                            avatar_bucket = :avatarBucket,
                            avatar_object_key = :avatarObjectKey,
                            model_config_id = :modelConfigId,
                            system_prompt = :systemPrompt,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :id
                        """)
                .param("id", agent.id())
                .param("name", agent.name())
                .param("description", agent.description())
                .param("avatarStorageType", agent.avatarStorageType())
                .param("avatarBucket", agent.avatarBucket())
                .param("avatarObjectKey", agent.avatarObjectKey())
                .param("modelConfigId", agent.modelConfigId())
                .param("systemPrompt", agent.systemPrompt())
                .update();
    }

    /**
     * 更新 Agent 是否允许创建新运行。
     *
     * @param agentId Agent 主键
     * @param enabled 是否启用
     * @return 是否更新成功
     */
    public boolean updateEnabled(long agentId, boolean enabled) {
        return agentDefinitionMapper.updateEnabled(agentId, enabled) == 1;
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
        replaceKnowledgeBindings(
                agentId,
                knowledgeBaseIds.stream()
                        .map(knowledgeBaseId -> new KnowledgeBindingRecord(
                                knowledgeBaseId,
                                true,
                                BigDecimal.ONE,
                                0,
                                "{}"))
                        .toList());
    }

    /**
     * 替换 Agent 草稿的知识库绑定和检索策略。
     *
     * @param agentId Agent 主键
     * @param bindings 知识库绑定
     */
    public void replaceKnowledgeBindings(
            long agentId,
            List<KnowledgeBindingRecord> bindings) {
        jdbcClient.sql(
                        """
                        DELETE FROM agent_draft_knowledge_base
                        WHERE agent_id = :agentId
                        """)
                .param("agentId", agentId)
                .update();
        for (KnowledgeBindingRecord binding : bindings) {
            jdbcClient.sql(
                            """
                            INSERT INTO agent_draft_knowledge_base (
                                agent_id, knowledge_base_id, enabled,
                                weight, priority, filter_expression
                            )
                            VALUES (
                                :agentId, :knowledgeBaseId, :enabled,
                                :weight, :priority, CAST(:filterExpression AS JSONB)
                            )
                            """)
                    .param("agentId", agentId)
                    .param("knowledgeBaseId", binding.knowledgeBaseId())
                    .param("enabled", binding.enabled())
                    .param("weight", binding.weight())
                    .param("priority", binding.priority())
                    .param("filterExpression", binding.filterExpressionJson())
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
     * 查询 Agent 草稿的完整知识库绑定。
     *
     * @param agentId Agent 主键
     * @return 知识库绑定
     */
    public List<KnowledgeBindingRecord> findKnowledgeBindings(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT knowledge_base_id, enabled, weight, priority,
                               filter_expression::text
                        FROM agent_draft_knowledge_base
                        WHERE agent_id = :agentId
                        ORDER BY priority DESC, knowledge_base_id
                        """)
                .param("agentId", agentId)
                .query((resultSet, rowNumber) -> new KnowledgeBindingRecord(
                        resultSet.getLong("knowledge_base_id"),
                        resultSet.getBoolean("enabled"),
                        resultSet.getObject("weight", BigDecimal.class),
                        resultSet.getInt("priority"),
                        resultSet.getString("filter_expression")))
                .list();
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
                resultSet.getBoolean("enabled"),
                resultSet.getString("avatar_storage_type"),
                resultSet.getString("avatar_bucket"),
                resultSet.getString("avatar_object_key"),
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
            boolean enabled,
            String avatarStorageType,
            String avatarBucket,
            String avatarObjectKey,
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
                    true,
                    null,
                    null,
                    null,
                    modelConfigId,
                    systemPrompt,
                    draftVersion,
                    updatedAt);
        }

        /**
         * 兼容已有带 Agent 类型的调用，默认启用且没有头像。
         *
         * @param id Agent 主键
         * @param name Agent 名称
         * @param description Agent 说明
         * @param status Agent 状态
         * @param agentType Agent 类型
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
                String agentType,
                long modelConfigId,
                String systemPrompt,
                long draftVersion,
                OffsetDateTime updatedAt) {
            this(
                    id,
                    name,
                    description,
                    status,
                    agentType,
                    true,
                    null,
                    null,
                    null,
                    modelConfigId,
                    systemPrompt,
                    draftVersion,
                    updatedAt);
        }
    }

    public record AgentPageQuery(
            String keyword,
            String agentType,
            Boolean enabled,
            String status,
            OffsetDateTime updatedFrom,
            OffsetDateTime updatedTo,
            int offset,
            int limit) {
    }

    public record AgentPageRecord(
            List<AgentRecord> items,
            long total) {
    }

    public record AgentAvatarStorageReference(
            long agentId,
            String storageType,
            String bucket,
            String objectKey) {
    }

    /**
     * Agent 草稿知识库绑定记录。
     *
     * @param knowledgeBaseId 知识库主键
     * @param enabled 是否参与检索
     * @param weight 融合权重
     * @param priority 优先级
     * @param filterExpressionJson 过滤条件 JSON
     */
    public record KnowledgeBindingRecord(
            long knowledgeBaseId,
            boolean enabled,
            BigDecimal weight,
            int priority,
            String filterExpressionJson) {
    }

    public record WorkflowRecord(
            long version,
            int schemaVersion,
            String workflowJson) {
    }
}
