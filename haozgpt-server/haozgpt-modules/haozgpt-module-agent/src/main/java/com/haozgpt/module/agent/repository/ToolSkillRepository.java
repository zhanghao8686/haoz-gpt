package com.haozgpt.module.agent.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ToolSkillRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建工具技能仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public ToolSkillRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 查询全部 HTTP 工具。
     *
     * @return 工具记录
     */
    public List<ToolRecord> findAllTools() {
        return jdbcClient.sql(toolSelect() + " ORDER BY id DESC")
                .query(this::mapTool)
                .list();
    }

    /**
     * 按主键查询 HTTP 工具。
     *
     * @param toolId 工具主键
     * @return 工具记录
     */
    public Optional<ToolRecord> findTool(long toolId) {
        return jdbcClient.sql(toolSelect() + " WHERE id = :toolId")
                .param("toolId", toolId)
                .query(this::mapTool)
                .optional();
    }

    /**
     * 创建 HTTP 工具并返回主键。
     *
     * @param tool 工具记录
     * @return 工具主键
     */
    public long createTool(ToolRecord tool) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_tool (
                            name, description, tool_type, builtin_code, business_api_code,
                            http_method, url_template,
                            allowed_hosts, request_headers, parameter_schema,
                            request_body_template, response_json_pointer,
                            connect_timeout_ms, read_timeout_ms,
                            max_response_bytes, max_output_bytes,
                            credential_header, encrypted_credential, config_json,
                            risk_level, default_confirmation_policy, status
                        )
                        VALUES (
                            :name, :description, :toolType, :builtinCode, :businessApiCode,
                            :method, :urlTemplate,
                            CAST(:allowedHosts AS JSONB), CAST(:requestHeaders AS JSONB),
                            CAST(:parameterSchema AS JSONB), CAST(:requestBodyTemplate AS JSONB),
                            :responseJsonPointer, :connectTimeoutMs, :readTimeoutMs,
                            :maxResponseBytes, :maxOutputBytes,
                            :credentialHeader, :encryptedCredential, CAST(:configJson AS JSONB),
                            :riskLevel, :defaultConfirmationPolicy, :status
                        )
                        RETURNING id
                        """)
                .params(toolParameters(tool))
                .query(Long.class)
                .single();
    }

    /**
     * 更新 HTTP 工具。
     *
     * @param tool 工具记录
     * @return 受影响记录数
     */
    public int updateTool(ToolRecord tool) {
        var parameters = new java.util.HashMap<>(toolParameters(tool));
        parameters.put("id", tool.id());
        return jdbcClient.sql(
                        """
                        UPDATE agent_tool
                        SET name = :name,
                            description = :description,
                            tool_type = :toolType,
                            builtin_code = :builtinCode,
                            business_api_code = :businessApiCode,
                            http_method = :method,
                            url_template = :urlTemplate,
                            allowed_hosts = CAST(:allowedHosts AS JSONB),
                            request_headers = CAST(:requestHeaders AS JSONB),
                            parameter_schema = CAST(:parameterSchema AS JSONB),
                            request_body_template = CAST(:requestBodyTemplate AS JSONB),
                            response_json_pointer = :responseJsonPointer,
                            connect_timeout_ms = :connectTimeoutMs,
                            read_timeout_ms = :readTimeoutMs,
                            max_response_bytes = :maxResponseBytes,
                            max_output_bytes = :maxOutputBytes,
                            credential_header = :credentialHeader,
                            encrypted_credential = :encryptedCredential,
                            config_json = CAST(:configJson AS JSONB),
                            risk_level = :riskLevel,
                            default_confirmation_policy = :defaultConfirmationPolicy,
                            status = :status,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :id
                        """)
                .params(parameters)
                .update();
    }

    /**
     * 查询全部声明式技能。
     *
     * @return 技能记录
     */
    public List<SkillRecord> findAllSkills() {
        return jdbcClient.sql(
                        """
                        SELECT id, name, description, manifest::text,
                               status, validation_result
                        FROM agent_skill
                        ORDER BY id DESC
                        """)
                .query(this::mapSkill)
                .list();
    }

    /**
     * 按主键查询声明式技能。
     *
     * @param skillId 技能主键
     * @return 技能记录
     */
    public Optional<SkillRecord> findSkill(long skillId) {
        return jdbcClient.sql(
                        """
                        SELECT id, name, description, manifest::text,
                               status, validation_result
                        FROM agent_skill
                        WHERE id = :skillId
                        """)
                .param("skillId", skillId)
                .query(this::mapSkill)
                .optional();
    }

    /**
     * 创建声明式技能并返回主键。
     *
     * @param skill 技能记录
     * @return 技能主键
     */
    public long createSkill(SkillRecord skill) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_skill (
                            name, description, manifest, status, validation_result
                        )
                        VALUES (
                            :name, :description, CAST(:manifest AS JSONB),
                            :status, :validationResult
                        )
                        RETURNING id
                        """)
                .param("name", skill.name())
                .param("description", skill.description())
                .param("manifest", skill.manifest())
                .param("status", skill.status())
                .param("validationResult", skill.validationResult())
                .query(Long.class)
                .single();
    }

    /**
     * 更新声明式技能。
     *
     * @param skill 技能记录
     * @return 受影响记录数
     */
    public int updateSkill(SkillRecord skill) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_skill
                        SET name = :name,
                            description = :description,
                            manifest = CAST(:manifest AS JSONB),
                            status = :status,
                            validation_result = :validationResult,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :id
                        """)
                .param("id", skill.id())
                .param("name", skill.name())
                .param("description", skill.description())
                .param("manifest", skill.manifest())
                .param("status", skill.status())
                .param("validationResult", skill.validationResult())
                .update();
    }

    /**
     * 查询给定主键中启用的工具。
     *
     * @param toolIds 工具主键
     * @return 启用工具主键
     */
    public Set<Long> findEnabledToolIds(Set<Long> toolIds) {
        return findIds(
                "SELECT id FROM agent_tool WHERE id IN (:ids) AND status = 'ENABLED'",
                toolIds);
    }

    /**
     * 查询 Agent 已绑定且启用的工具。
     *
     * @param agentId Agent 主键
     * @param toolIds 工具主键
     * @return 已绑定启用工具主键
     */
    public Set<Long> findBoundEnabledToolIds(long agentId, Set<Long> toolIds) {
        if (toolIds.isEmpty()) {
            return Set.of();
        }
        return jdbcClient.sql(
                        """
                        SELECT binding.tool_id
                        FROM agent_draft_tool binding
                        JOIN agent_tool tool ON tool.id = binding.tool_id
                        WHERE binding.agent_id = :agentId
                          AND binding.tool_id IN (:ids)
                          AND tool.status = 'ENABLED'
                        """)
                .param("agentId", agentId)
                .param("ids", toolIds)
                .query(Long.class)
                .list()
                .stream()
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 查询给定主键中启用且校验有效的技能。
     *
     * @param skillIds 技能主键
     * @return 启用技能主键
     */
    public Set<Long> findEnabledSkillIds(Set<Long> skillIds) {
        return findIds(
                """
                SELECT id
                FROM agent_skill
                WHERE id IN (:ids)
                  AND status = 'ENABLED'
                  AND validation_result = 'VALID'
                """,
                skillIds);
    }

    /**
     * 查询 Agent 已绑定且启用的技能。
     *
     * @param agentId Agent 主键
     * @param skillIds 技能主键
     * @return 已绑定启用技能主键
     */
    public Set<Long> findBoundEnabledSkillIds(long agentId, Set<Long> skillIds) {
        if (skillIds.isEmpty()) {
            return Set.of();
        }
        return jdbcClient.sql(
                        """
                        SELECT binding.skill_id
                        FROM agent_draft_skill binding
                        JOIN agent_skill skill ON skill.id = binding.skill_id
                        WHERE binding.agent_id = :agentId
                          AND binding.skill_id IN (:ids)
                          AND skill.status = 'ENABLED'
                          AND skill.validation_result = 'VALID'
                        """)
                .param("agentId", agentId)
                .param("ids", skillIds)
                .query(Long.class)
                .list()
                .stream()
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 替换 Agent 草稿绑定的工具与技能。
     *
     * @param agentId Agent 主键
     * @param toolIds 工具主键
     * @param skillIds 技能主键
     */
    public void replaceAgentBindings(
            long agentId,
            List<AgentToolBindingRecord> toolBindings,
            Set<Long> skillIds) {
        jdbcClient.sql("DELETE FROM agent_draft_tool WHERE agent_id = :agentId")
                .param("agentId", agentId)
                .update();
        jdbcClient.sql("DELETE FROM agent_draft_skill WHERE agent_id = :agentId")
                .param("agentId", agentId)
                .update();
        for (AgentToolBindingRecord binding : toolBindings) {
            jdbcClient.sql(
                            """
                            INSERT INTO agent_draft_tool (
                                agent_id, tool_id, confirmation_policy, tool_order
                            )
                            VALUES (
                                :agentId, :toolId, :confirmationPolicy, :toolOrder
                            )
                            """)
                    .param("agentId", agentId)
                    .param("toolId", binding.toolId())
                    .param("confirmationPolicy", binding.confirmationPolicy())
                    .param("toolOrder", binding.toolOrder())
                    .update();
        }
        for (Long skillId : skillIds) {
            jdbcClient.sql(
                            """
                            INSERT INTO agent_draft_skill (agent_id, skill_id)
                            VALUES (:agentId, :skillId)
                            """)
                    .param("agentId", agentId)
                    .param("skillId", skillId)
                    .update();
        }
    }

    /**
     * 查询 Agent 草稿绑定的工具主键。
     *
     * @param agentId Agent 主键
     * @return 工具主键
     */
    public Set<Long> findAgentToolIds(long agentId) {
        return findAgentToolBindings(agentId).stream()
                .map(AgentToolBindingRecord::toolId)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 按声明顺序查询 Agent 草稿绑定的工具和确认策略。
     *
     * @param agentId Agent 主键
     * @return 工具绑定
     */
    public List<AgentToolBindingRecord> findAgentToolBindings(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT tool_id, confirmation_policy, tool_order
                        FROM agent_draft_tool
                        WHERE agent_id = :agentId
                        ORDER BY tool_order, tool_id
                        """)
                .param("agentId", agentId)
                .query((resultSet, rowNumber) -> new AgentToolBindingRecord(
                        resultSet.getLong("tool_id"),
                        resultSet.getString("confirmation_policy"),
                        resultSet.getInt("tool_order")))
                .list();
    }

    /**
     * 查询 Agent 草稿绑定的技能主键。
     *
     * @param agentId Agent 主键
     * @return 技能主键
     */
    public Set<Long> findAgentSkillIds(long agentId) {
        return findBindingIds("agent_draft_skill", "skill_id", agentId);
    }

    /**
     * 查询一组存在且启用的主键。
     *
     * @param sql 查询语句
     * @param ids 主键
     * @return 查询结果
     */
    private Set<Long> findIds(String sql, Set<Long> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        return jdbcClient.sql(sql)
                .param("ids", ids)
                .query(Long.class)
                .list()
                .stream()
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 查询 Agent 能力绑定主键。
     *
     * @param tableName 绑定表
     * @param idColumn 主键字段
     * @param agentId Agent 主键
     * @return 绑定主键
     */
    private Set<Long> findBindingIds(
            String tableName,
            String idColumn,
            long agentId) {
        return jdbcClient.sql(
                        "SELECT " + idColumn + " FROM " + tableName
                                + " WHERE agent_id = :agentId ORDER BY " + idColumn)
                .param("agentId", agentId)
                .query(Long.class)
                .set();
    }

    /**
     * 提供 HTTP 工具公共查询字段。
     *
     * @return SELECT 语句
     */
    private String toolSelect() {
        return """
                SELECT id, name, description, tool_type, builtin_code, business_api_code,
                       http_method, url_template,
                       allowed_hosts::text, request_headers::text,
                       parameter_schema::text, request_body_template::text,
                       response_json_pointer, connect_timeout_ms, read_timeout_ms,
                       max_response_bytes, max_output_bytes,
                       credential_header, encrypted_credential, config_json::text,
                       risk_level, default_confirmation_policy, status
                FROM agent_tool
                """;
    }

    /**
     * 建立 HTTP 工具写入参数。
     *
     * @param tool 工具记录
     * @return JDBC 参数
     */
    private java.util.Map<String, Object> toolParameters(ToolRecord tool) {
        java.util.Map<String, Object> parameters = new java.util.HashMap<>();
        parameters.put("name", tool.name());
        parameters.put("description", tool.description());
        parameters.put("toolType", tool.toolType());
        parameters.put("builtinCode", tool.builtinCode());
        parameters.put("businessApiCode", tool.businessApiCode());
        parameters.put("method", tool.method());
        parameters.put("urlTemplate", tool.urlTemplate());
        parameters.put("allowedHosts", tool.allowedHosts());
        parameters.put("requestHeaders", tool.requestHeaders());
        parameters.put("parameterSchema", tool.parameterSchema());
        parameters.put("requestBodyTemplate", tool.requestBodyTemplate());
        parameters.put("responseJsonPointer", tool.responseJsonPointer());
        parameters.put("connectTimeoutMs", tool.connectTimeoutMs());
        parameters.put("readTimeoutMs", tool.readTimeoutMs());
        parameters.put("maxResponseBytes", tool.maxResponseBytes());
        parameters.put("maxOutputBytes", tool.maxOutputBytes());
        parameters.put("credentialHeader", tool.credentialHeader());
        parameters.put("encryptedCredential", tool.encryptedCredential());
        parameters.put("configJson", tool.configJson());
        parameters.put("riskLevel", tool.riskLevel());
        parameters.put("defaultConfirmationPolicy", tool.defaultConfirmationPolicy());
        parameters.put("status", tool.status());
        return parameters;
    }

    /**
     * 将查询行转换为工具记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 工具记录
     * @throws SQLException 字段读取失败
     */
    private ToolRecord mapTool(ResultSet resultSet, int rowNumber) throws SQLException {
        return new ToolRecord(
                resultSet.getLong("id"),
                resultSet.getString("name"),
                resultSet.getString("description"),
                resultSet.getString("tool_type"),
                resultSet.getString("builtin_code"),
                resultSet.getString("business_api_code"),
                resultSet.getString("http_method"),
                resultSet.getString("url_template"),
                resultSet.getString("allowed_hosts"),
                resultSet.getString("request_headers"),
                resultSet.getString("parameter_schema"),
                resultSet.getString("request_body_template"),
                resultSet.getString("response_json_pointer"),
                resultSet.getInt("connect_timeout_ms"),
                resultSet.getInt("read_timeout_ms"),
                resultSet.getInt("max_response_bytes"),
                resultSet.getInt("max_output_bytes"),
                resultSet.getString("credential_header"),
                resultSet.getString("encrypted_credential"),
                resultSet.getString("config_json"),
                resultSet.getString("risk_level"),
                resultSet.getString("default_confirmation_policy"),
                resultSet.getString("status"));
    }

    /**
     * 将查询行转换为技能记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 技能记录
     * @throws SQLException 字段读取失败
     */
    private SkillRecord mapSkill(ResultSet resultSet, int rowNumber) throws SQLException {
        return new SkillRecord(
                resultSet.getLong("id"),
                resultSet.getString("name"),
                resultSet.getString("description"),
                resultSet.getString("manifest"),
                resultSet.getString("status"),
                resultSet.getString("validation_result"));
    }

    public record ToolRecord(
            Long id,
            String name,
            String description,
            String toolType,
            String builtinCode,
            String businessApiCode,
            String method,
            String urlTemplate,
            String allowedHosts,
            String requestHeaders,
            String parameterSchema,
            String requestBodyTemplate,
            String responseJsonPointer,
            int connectTimeoutMs,
            int readTimeoutMs,
            int maxResponseBytes,
            int maxOutputBytes,
            String credentialHeader,
            String encryptedCredential,
            String configJson,
            String riskLevel,
            String defaultConfirmationPolicy,
            String status) {

        /**
         * 兼容旧版 HTTP 工具记录构造方式。
         */
        public ToolRecord(
                Long id,
                String name,
                String description,
                String toolType,
                String method,
                String urlTemplate,
                String allowedHosts,
                String requestHeaders,
                String parameterSchema,
                String requestBodyTemplate,
                String responseJsonPointer,
                int connectTimeoutMs,
                int readTimeoutMs,
                int maxResponseBytes,
                int maxOutputBytes,
                String credentialHeader,
                String encryptedCredential,
                String status) {
            this(
                    id,
                    name,
                    description,
                    toolType,
                    null,
                    null,
                    method,
                    urlTemplate,
                    allowedHosts,
                    requestHeaders,
                    parameterSchema,
                    requestBodyTemplate,
                    responseJsonPointer,
                    connectTimeoutMs,
                    readTimeoutMs,
                    maxResponseBytes,
                    maxOutputBytes,
                    credentialHeader,
                    encryptedCredential,
                    "{}",
                    "LOW",
                    "NONE",
                    status);
        }
    }

    public record AgentToolBindingRecord(
            long toolId,
            String confirmationPolicy,
            int toolOrder) {
    }

    public record SkillRecord(
            Long id,
            String name,
            String description,
            String manifest,
            String status,
            String validationResult) {
    }
}
