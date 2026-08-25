package com.haozgpt.module.agent.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.haozgpt.module.agent.repository.AgentRepository.AgentRecord;
import com.haozgpt.module.agent.repository.AgentRepository.AgentPageQuery;
import com.haozgpt.module.agent.repository.ConversationAgentRepository.ConversationDraftCommand;
import com.haozgpt.module.agent.repository.mapper.AgentDefinitionMapper;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import java.nio.file.Path;
import java.nio.file.Files;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Set;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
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
    private static SqlSession sqlSession;
    private static AgentDefinitionMapper agentDefinitionMapper;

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
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(AgentDefinitionMapper.class);
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setConfiguration(configuration);
        factoryBean.setPlugins(interceptor);
        sqlSession = factoryBean.getObject().openSession(true);
        agentDefinitionMapper = sqlSession.getMapper(AgentDefinitionMapper.class);
    }

    /**
     * 关闭 MyBatis 测试会话和 PostgreSQL。
     */
    @AfterAll
    static void closeResources() {
        if (sqlSession != null) {
            sqlSession.close();
        }
        POSTGRES.stop();
    }

    /**
     * 验证 Agent 草稿、知识库关联和多个工作流版本可以持久化并恢复。
     */
    @Test
    void persistsAgentAndVersionedWorkflowJson() {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        seedReferences(jdbcClient);
        AgentRepository repository = new AgentRepository(jdbcClient, agentDefinitionMapper);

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
     * 验证 Agent 管理分页按更新时间和主键稳定排序，并支持启停筛选。
     */
    @Test
    void pagesAndFiltersAgentManagementRecords() {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        seedReferences(jdbcClient);
        AgentRepository repository = new AgentRepository(jdbcClient, agentDefinitionMapper);
        long firstId = repository.createAgent(agent("分页助手一"));
        long secondId = repository.createAgent(agent("分页助手二"));
        long thirdId = repository.createAgent(agent("分页助手三"));
        jdbcClient.sql(
                        """
                        UPDATE agent_definition
                        SET updated_at = TIMESTAMPTZ '2026-08-20 08:00:00+00'
                        WHERE id IN (:firstId, :secondId, :thirdId)
                        """)
                .param("firstId", firstId)
                .param("secondId", secondId)
                .param("thirdId", thirdId)
                .update();

        var firstPage = repository.findAgentPage(new AgentPageQuery(
                "分页助手",
                "WORKFLOW",
                true,
                "DRAFT",
                null,
                null,
                0,
                2));

        assertThat(firstPage.total()).isEqualTo(3);
        assertThat(firstPage.items())
                .extracting(AgentRecord::id)
                .containsExactly(thirdId, secondId);

        assertThat(repository.updateEnabled(secondId, false)).isTrue();
        var disabled = repository.findAgentPage(new AgentPageQuery(
                "分页助手",
                "WORKFLOW",
                false,
                "DRAFT",
                null,
                null,
                0,
                20));
        assertThat(disabled.items())
                .extracting(AgentRecord::id)
                .containsExactly(secondId);
    }

    /**
     * 验证治理查询只返回对象三元组完整的 Agent 头像。
     */
    @Test
    void listsCompleteAgentAvatarStorageReferences() {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        seedReferences(jdbcClient);
        AgentRepository repository =
                new AgentRepository(jdbcClient, agentDefinitionMapper);
        long agentId = repository.createAgent(new AgentRecord(
                null,
                "治理头像助手",
                null,
                "DRAFT",
                "WORKFLOW",
                true,
                "MINIO",
                "agent-assets",
                "avatars/governance.png",
                1L,
                "回答问题",
                0L,
                null));

        assertThat(repository.findAvatarStorageReferences())
                .extracting(
                        AgentRepository.AgentAvatarStorageReference::agentId,
                        AgentRepository.AgentAvatarStorageReference::storageType,
                        AgentRepository.AgentAvatarStorageReference::bucket,
                        AgentRepository.AgentAvatarStorageReference::objectKey)
                .contains(tuple(
                        agentId,
                        "MINIO",
                        "agent-assets",
                        "avatars/governance.png"));
    }

    /**
     * 验证对话草稿持久化生成、意图和知识未命中配置。
     */
    @Test
    void persistsConversationGenerationConfiguration() {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        seedReferences(jdbcClient);
        AgentRepository agentRepository =
                new AgentRepository(jdbcClient, agentDefinitionMapper);
        ConversationAgentRepository conversationRepository =
                new ConversationAgentRepository(jdbcClient);
        long agentId = agentRepository.createAgent(new AgentRecord(
                null,
                "对话配置助手",
                null,
                "DRAFT",
                "CONVERSATION",
                1L,
                "回答问题",
                0L,
                null));
        conversationRepository.createDefaultDraft(agentId);

        conversationRepository.updateDraft(new ConversationDraftCommand(
                agentId,
                "你好",
                "[]",
                "HYBRID",
                null,
                1800,
                null,
                false,
                new BigDecimal("0.700"),
                12,
                8,
                "PRIORITY_WEIGHTED",
                true,
                1L,
                "MODEL_FALLBACK",
                "知识不足时由模型辅助回答"));

        assertThat(conversationRepository.findDraft(agentId)).get()
                .satisfies(draft -> {
                    assertThat(draft.temperature()).isEqualByComparingTo("0.700");
                    assertThat(draft.contextMessageCount()).isEqualTo(12);
                    assertThat(draft.topK()).isEqualTo(8);
                    assertThat(draft.sortStrategy()).isEqualTo("PRIORITY_WEIGHTED");
                    assertThat(draft.intentRoutingEnabled()).isTrue();
                    assertThat(draft.intentModelConfigId()).isEqualTo(1L);
                    assertThat(draft.fallbackPolicy()).isEqualTo("MODEL_FALLBACK");
                    assertThat(draft.fallbackMessage())
                            .isEqualTo("知识不足时由模型辅助回答");
                });
    }

    /**
     * 验证意图路由可以按优先级持久化、更新和删除。
     */
    @Test
    void persistsIntentRoutesInStablePriorityOrder() {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        seedReferences(jdbcClient);
        AgentRepository agentRepository =
                new AgentRepository(jdbcClient, agentDefinitionMapper);
        IntentRouteRepository routeRepository = new IntentRouteRepository(jdbcClient);
        long agentId = agentRepository.createAgent(new AgentRecord(
                null,
                "意图路由助手",
                null,
                "DRAFT",
                "CONVERSATION",
                1L,
                "回答问题",
                0L,
                null));

        var lowPriority = routeRepository.create(new IntentRouteRepository.IntentRouteRecord(
                null,
                agentId,
                "DEFAULT",
                "默认路由",
                null,
                "RULE",
                "{\"schemaVersion\":1}",
                "SMALL_TALK",
                "{}",
                0,
                true,
                true,
                null,
                null));
        var highPriority = routeRepository.create(new IntentRouteRepository.IntentRouteRecord(
                null,
                agentId,
                "SAFETY",
                "安全敏感",
                null,
                "RULE",
                "{\"schemaVersion\":1,\"keywords\":[\"密码\"]}",
                "SAFETY_SENSITIVE",
                "{\"message\":\"无法处理该请求\"}",
                100,
                true,
                false,
                null,
                null));

        assertThat(routeRepository.findByAgentId(agentId))
                .extracting(IntentRouteRepository.IntentRouteRecord::id)
                .containsExactly(highPriority.id(), lowPriority.id());

        var disabled = routeRepository.update(new IntentRouteRepository.IntentRouteRecord(
                highPriority.id(),
                agentId,
                highPriority.intentCode(),
                highPriority.name(),
                highPriority.description(),
                highPriority.recognitionMode(),
                highPriority.recognitionConfigJson(),
                highPriority.targetType(),
                highPriority.targetConfigJson(),
                highPriority.priority(),
                false,
                false,
                highPriority.createdAt(),
                highPriority.updatedAt()));
        assertThat(disabled).get()
                .extracting(IntentRouteRepository.IntentRouteRecord::enabled)
                .isEqualTo(false);

        assertThat(routeRepository.delete(agentId, lowPriority.id())).isTrue();
        assertThat(routeRepository.findByAgentId(agentId))
                .extracting(IntentRouteRepository.IntentRouteRecord::id)
                .containsExactly(highPriority.id());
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
     * 创建分页测试使用的 Agent 记录。
     *
     * @param name Agent 名称
     * @return Agent 记录
     */
    private AgentRecord agent(String name) {
        return new AgentRecord(
                null,
                name,
                null,
                "DRAFT",
                "WORKFLOW",
                1L,
                "回答问题",
                0L,
                null);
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
                        ON CONFLICT (name) DO NOTHING
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name
                        )
                        VALUES (1, '对话模型', 'CHAT', 'chat-model')
                        ON CONFLICT (provider_id, capability, model_name) DO NOTHING
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name, embedding_dimension
                        )
                        VALUES (1, '向量模型', 'EMBEDDING', 'embedding-model', 1024)
                        ON CONFLICT (provider_id, capability, model_name) DO NOTHING
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_base (name, embedding_model_config_id)
                        VALUES ('产品知识', 2)
                        ON CONFLICT (name) DO NOTHING
                        """)
                .update();
    }
}
