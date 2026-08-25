package com.haozgpt.module.agent.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.module.agent.repository.AgentRepository.AgentRecord;
import com.haozgpt.module.agent.repository.ToolSkillRepository.SkillRecord;
import com.haozgpt.module.agent.repository.ToolSkillRepository.ToolRecord;
import java.nio.file.Path;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Set;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class ToolSkillRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.6-pg17"));
    private static final Path PROJECT_ROOT =
            Path.of(System.getProperty("basedir"), "..", "..", "..")
                    .toAbsolutePath()
                    .normalize();
    private static DataSource dataSource;

    /**
     * 启动 PostgreSQL 并执行工具技能依赖的迁移。
     */
    @BeforeAll
    static void prepareDatabase() throws Exception {
        POSTGRES.start();
        PGSimpleDataSource postgresDataSource = new PGSimpleDataSource();
        postgresDataSource.setURL(POSTGRES.getJdbcUrl());
        postgresDataSource.setUser(POSTGRES.getUsername());
        postgresDataSource.setPassword(POSTGRES.getPassword());
        dataSource = postgresDataSource;
        try (Connection connection = dataSource.getConnection()) {
            executeAllMigrations(connection);
        }
    }

    /**
     * 验证工具、技能及 Agent 草稿绑定可以持久化。
     */
    @Test
    void persistsToolsSkillsAndAgentBindings() {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        seedReferences(jdbcClient);
        AgentRepository agentRepository = new AgentRepository(jdbcClient);
        ToolSkillRepository repository = new ToolSkillRepository(jdbcClient);
        long agentId = agentRepository.createAgent(new AgentRecord(
                null,
                "工具助手",
                null,
                "DRAFT",
                1L,
                "按需调用工具",
                0L,
                null));
        long toolId = repository.createTool(new ToolRecord(
                null,
                "订单查询",
                null,
                "HTTP",
                null,
                null,
                "GET",
                "https://api.example.com/orders",
                "[\"api.example.com\"]",
                "{}",
                "{}",
                "{}",
                null,
                5000,
                30000,
                1048576,
                262144,
                "Authorization",
                "v1:encrypted",
                "{}",
                "LOW",
                "NONE",
                "ENABLED"));
        long skillId = repository.createSkill(new SkillRecord(
                null,
                "售后技能",
                "处理售后问题",
                "{\"schemaVersion\":1}",
                "ENABLED",
                "VALID"));
        repository.replaceAgentBindings(
                agentId,
                List.of(new ToolSkillRepository.AgentToolBindingRecord(
                        toolId,
                        "EACH_CALL",
                        3)),
                Set.of(skillId));

        assertThat(repository.findEnabledToolIds(Set.of(toolId))).containsExactly(toolId);
        assertThat(repository.findBoundEnabledToolIds(agentId, Set.of(toolId)))
                .containsExactly(toolId);
        assertThat(repository.findBoundEnabledSkillIds(agentId, Set.of(skillId)))
                .containsExactly(skillId);
        assertThat(repository.findTool(toolId)).get()
                .extracting(ToolRecord::encryptedCredential)
                .isEqualTo("v1:encrypted");
        assertThat(repository.findAgentToolBindings(agentId))
                .containsExactly(new ToolSkillRepository.AgentToolBindingRecord(
                        toolId,
                        "EACH_CALL",
                        3));
    }

    /**
     * 验证三类工具的注册编码和默认确认策略可以持久化。
     */
    @Test
    void persistsBuiltinAndBusinessApiToolDefinitions() {
        ToolSkillRepository repository = new ToolSkillRepository(JdbcClient.create(dataSource));
        long builtinId = repository.createTool(new ToolRecord(
                null,
                "当前时间",
                null,
                "BUILTIN",
                "current_time",
                null,
                null,
                null,
                null,
                "{}",
                "{}",
                "{}",
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null,
                "{\"timezone\":\"Asia/Shanghai\"}",
                "LOW",
                "NONE",
                "ENABLED"));
        long businessApiId = repository.createTool(new ToolRecord(
                null,
                "业务订单查询",
                null,
                "BUSINESS_API",
                null,
                "order_query",
                null,
                null,
                null,
                "{}",
                "{}",
                "{}",
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null,
                "{}",
                "HIGH",
                "EACH_CALL",
                "ENABLED"));

        assertThat(repository.findTool(builtinId)).get()
                .extracting(
                        ToolRecord::toolType,
                        ToolRecord::builtinCode,
                        ToolRecord::riskLevel)
                .containsExactly("BUILTIN", "current_time", "LOW");
        assertThat(repository.findTool(businessApiId)).get()
                .extracting(
                        ToolRecord::toolType,
                        ToolRecord::businessApiCode,
                        ToolRecord::defaultConfirmationPolicy)
                .containsExactly("BUSINESS_API", "order_query", "EACH_CALL");
    }

    /**
     * 验证 V5 新增表和字段全部有中文注释。
     */
    @Test
    void migrationAddsChineseCommentsForToolSkillTablesAndColumns() throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet comments = statement.executeQuery(
                        """
                        SELECT obj_description(relation.oid, 'pg_class')
                        FROM pg_class relation
                        JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                        WHERE namespace.nspname = 'public'
                          AND relation.relname IN (
                              'agent_tool', 'agent_skill',
                              'agent_draft_tool', 'agent_draft_skill'
                          )
                          AND relation.relkind = 'r'
                        UNION ALL
                        SELECT col_description(relation.oid, attribute.attnum)
                        FROM pg_class relation
                        JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                        JOIN pg_attribute attribute ON attribute.attrelid = relation.oid
                        WHERE namespace.nspname = 'public'
                          AND relation.relname IN (
                              'agent_tool', 'agent_skill',
                              'agent_draft_tool', 'agent_draft_skill'
                          )
                          AND relation.relkind = 'r'
                          AND attribute.attnum > 0
                          AND NOT attribute.attisdropped
                        """)) {
            int commentCount = 0;
            while (comments.next()) {
                assertThat(comments.getString(1)).containsPattern("[\\u4e00-\\u9fff]");
                commentCount++;
            }
            assertThat(commentCount).isGreaterThan(30);
        }
    }

    /**
     * 执行一份根迁移 SQL。
     *
     * @param connection 数据库连接
     * @param fileName 迁移文件名
     */
    private static void executeMigration(Connection connection, String fileName) {
        Path migration = PROJECT_ROOT.resolve("db/migration").resolve(fileName);
        if (!fileName.startsWith("V3__")) {
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(migration));
            return;
        }
        try {
            String script = Files.readString(migration).replace("${vectorDimension}", "1024");
            try (Statement statement = connection.createStatement()) {
                for (String sql : script.split(";")) {
                    if (!sql.isBlank()) {
                        statement.execute(sql);
                    }
                }
            }
        } catch (java.io.IOException | java.sql.SQLException exception) {
            throw new IllegalStateException("执行向量迁移失败", exception);
        }
    }

    /**
     * 执行当前项目全部数据库迁移。
     *
     * @param connection 数据库连接
     */
    private static void executeAllMigrations(Connection connection) {
        executeMigration(connection, "V1__create_system_foundation.sql");
        executeMigration(connection, "V2__create_knowledge_processing.sql");
        executeMigration(connection, "V3__create_knowledge_vector_index.sql");
        executeMigration(connection, "V4__create_agent_draft.sql");
        executeMigration(connection, "V5__create_agent_tool_skill.sql");
        executeMigration(connection, "V6__create_agent_execution.sql");
        executeMigration(connection, "V7__create_agent_publication.sql");
        executeMigration(connection, "V8__create_agent_conversation.sql");
        executeMigration(connection, "V9__support_embedding_model_rebuild.sql");
        executeMigration(connection, "V10__create_platform_experience_support.sql");
        executeMigration(connection, "V11__add_conversation_agent_and_knowledge_import.sql");
        executeMigration(connection, "V12__add_agent_orchestration_and_tool_audit.sql");
    }

    /**
     * 写入 Agent 外键所需的模型记录。
     *
     * @param jdbcClient JDBC 客户端
     */
    private void seedReferences(JdbcClient jdbcClient) {
        jdbcClient.sql(
                        """
                        INSERT INTO sys_ai_provider (
                            name, provider_type, base_url, encrypted_api_key
                        )
                        VALUES ('工具测试供应商', 'OPENAI_COMPATIBLE',
                                'https://example.com/v1', 'encrypted')
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name
                        )
                        VALUES (1, '工具测试对话模型', 'CHAT', 'chat-model')
                        """)
                .update();
    }
}
