package com.haozgpt.module.agent.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.module.agent.repository.AgentRepository.AgentRecord;
import java.nio.file.Path;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class AgentRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.6-pg17"));
    private static final Path PROJECT_ROOT =
            Path.of(System.getProperty("basedir"), "..", "..", "..")
                    .toAbsolutePath()
                    .normalize();
    private static DataSource dataSource;

    /**
     * 启动 PostgreSQL 并执行 Agent 所依赖的迁移。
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
     * 验证 Agent 草稿、知识库关联和多个工作流版本可以持久化并恢复。
     */
    @Test
    void persistsAgentAndVersionedWorkflowJson() {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        seedReferences(jdbcClient);
        AgentRepository repository = new AgentRepository(jdbcClient);

        long agentId = repository.createAgent(new AgentRecord(
                null,
                "客服助手",
                "回答产品问题",
                "DRAFT",
                1L,
                "只根据可靠信息回答",
                0L,
                null));
        repository.replaceKnowledgeBaseIds(agentId, Set.of(1L));
        long firstVersion = repository.reserveNextWorkflowVersion(agentId);
        repository.saveWorkflow(
                agentId,
                firstVersion,
                1,
                "{\"schemaVersion\":1,\"nodes\":[],\"edges\":[]}");
        long secondVersion = repository.reserveNextWorkflowVersion(agentId);
        repository.saveWorkflow(
                agentId,
                secondVersion,
                1,
                "{\"schemaVersion\":1,\"nodes\":[{\"id\":\"start\"}],\"edges\":[]}");

        assertThat(repository.findAgent(agentId)).get()
                .extracting(AgentRecord::draftVersion)
                .isEqualTo(2L);
        assertThat(repository.findAgent(agentId)).get()
                .extracting(AgentRecord::updatedAt)
                .isNotNull();
        assertThat(repository.findKnowledgeBaseIds(agentId)).containsExactly(1L);
        assertThat(repository.findLatestWorkflow(agentId)).get()
                .satisfies(workflow -> {
                    assertThat(workflow.version()).isEqualTo(2L);
                    assertThat(workflow.workflowJson())
                            .contains("\"id\"", "\"start\"");
                });
    }

    /**
     * 验证 V4 创建的表和字段全部有中文注释。
     */
    @Test
    void migrationAddsChineseCommentsForAgentTablesAndColumns() throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            try (ResultSet comments = statement.executeQuery(
                    """
                    SELECT obj_description(relation.oid, 'pg_class')
                    FROM pg_class relation
                    JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                    WHERE namespace.nspname = 'public'
                      AND relation.relname LIKE 'agent_%'
                      AND relation.relkind = 'r'
                    UNION ALL
                    SELECT col_description(relation.oid, attribute.attnum)
                    FROM pg_class relation
                    JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                    JOIN pg_attribute attribute ON attribute.attrelid = relation.oid
                    WHERE namespace.nspname = 'public'
                      AND relation.relname LIKE 'agent_%'
                      AND relation.relkind = 'r'
                      AND attribute.attnum > 0
                      AND NOT attribute.attisdropped
                    """)) {
                int commentCount = 0;
                while (comments.next()) {
                    assertThat(comments.getString(1)).containsPattern("[\\u4e00-\\u9fff]");
                    commentCount++;
                }
                assertThat(commentCount).isGreaterThan(20);
            }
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
    }

    /**
     * 写入 Agent 外键所需的模型和知识库。
     *
     * @param jdbcClient JDBC 客户端
     */
    private void seedReferences(JdbcClient jdbcClient) {
        jdbcClient.sql(
                        """
                        INSERT INTO sys_ai_provider (
                            name, provider_type, base_url, encrypted_api_key
                        )
                        VALUES ('测试供应商', 'OPENAI_COMPATIBLE', 'https://example.com/v1', 'encrypted')
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name
                        )
                        VALUES (1, '对话模型', 'CHAT', 'chat-model')
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name, embedding_dimension
                        )
                        VALUES (1, '向量模型', 'EMBEDDING', 'embedding-model', 1024)
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_base (name, embedding_model_config_id)
                        VALUES ('产品知识', 2)
                        """)
                .update();
    }
}
