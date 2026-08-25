package com.haozgpt.module.agent.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.module.agent.repository.AgentRunRepository.AgentRunRecord;
import com.haozgpt.module.agent.repository.AgentRunRepository.KnowledgeUsageRecord;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class AgentRunRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.6-pg17"));
    private static final Path PROJECT_ROOT =
            Path.of(System.getProperty("basedir"), "..", "..", "..")
                    .toAbsolutePath()
                    .normalize();
    private static DataSource dataSource;

    /**
     * 启动 PostgreSQL 并执行运行记录所依赖的迁移。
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
     * 确保每项测试都具有稳定的 Agent 外键数据。
     */
    @BeforeEach
    void prepareAgent() {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql("TRUNCATE agent_run RESTART IDENTITY CASCADE").update();
        seedAgent(jdbcClient);
    }

    /**
     * 验证运行和节点状态、脱敏输入输出及失败定位可以持久化恢复。
     */
    @Test
    void persistsRunAndNodeExecutionState() {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        AgentRunRepository repository = new AgentRunRepository(jdbcClient);

        long runId = repository.createRun(
                1L,
                "DRAFT",
                2L,
                "request-1",
                "{\"message\":\"***\"}");
        repository.startNode(
                runId,
                1,
                "llm",
                "LLM",
                "{\"message\":\"***\"}");
        repository.completeNode(
                runId,
                "llm",
                "{\"output\":\"回答\"}",
                18L);
        repository.completeRun(runId, "回答", 25L);

        assertThat(jdbcClient.sql("SELECT trace_id FROM agent_run WHERE id = :runId")
                        .param("runId", runId)
                        .query(String.class)
                        .single())
                .isEqualTo("request-1");
        assertThat(repository.findRun(runId)).get()
                .satisfies(run -> {
                    assertThat(run.status()).isEqualTo("SUCCEEDED");
                    assertThat(run.workflowSource()).isEqualTo("DRAFT");
                    assertThat(run.workflowVersion()).isEqualTo(2L);
                    assertThat(run.inputSummary()).doesNotContain("secret");
                    assertThat(run.finalOutput()).isEqualTo("回答");
                });
        assertThat(repository.findNodes(runId)).singleElement()
                .satisfies(node -> {
                    assertThat(node.nodeId()).isEqualTo("llm");
                    assertThat(node.status()).isEqualTo("SUCCEEDED");
                    assertThat(node.durationMs()).isEqualTo(18L);
                });
    }

    /**
     * 验证运行失败会保留稳定错误类型和失败节点。
     */
    @Test
    void persistsFailedRunWithoutRawException() {
        AgentRunRepository repository = new AgentRunRepository(JdbcClient.create(dataSource));
        long runId = repository.createRun(
                1L,
                "DRAFT",
                2L,
                "request-2",
                "{\"message\":\"问题\"}");
        repository.startNode(runId, 1, "tool", "HTTP_TOOL", "{}");
        repository.failNode(
                runId,
                "tool",
                "workflow-node-failed",
                "HTTP 工具执行失败",
                9L);
        repository.failRun(
                runId,
                "tool",
                "workflow-node-failed",
                "HTTP 工具执行失败",
                12L);

        assertThat(repository.findRun(runId)).get()
                .extracting(
                        AgentRunRecord::status,
                        AgentRunRecord::failedNodeId,
                        AgentRunRecord::errorType,
                        AgentRunRecord::errorSummary)
                .containsExactly(
                        "FAILED",
                        "tool",
                        "workflow-node-failed",
                        "HTTP 工具执行失败");
    }

    /**
     * 验证运行终态只能从 RUNNING 转换一次。
     */
    @Test
    void changesTerminalStateOnlyOnce() {
        AgentRunRepository repository = new AgentRunRepository(JdbcClient.create(dataSource));
        long runId = repository.createRun(
                1L,
                "DRAFT",
                2L,
                "request-terminal",
                "{\"message\":\"问题\"}");

        assertThat(repository.completeRun(runId, "最终回答", 20L)).isTrue();
        assertThat(repository.failRun(
                        runId,
                        "llm",
                        "workflow-node-failed",
                        "迟到的失败",
                        30L))
                .isFalse();

        assertThat(repository.findRun(runId)).get()
                .satisfies(run -> {
                    assertThat(run.status()).isEqualTo("SUCCEEDED");
                    assertThat(run.finalOutput()).isEqualTo("最终回答");
                    assertThat(run.errorType()).isNull();
                    assertThat(run.errorSummary()).isNull();
                });
    }

    /**
     * 验证同一知识节点和知识库的使用事实按唯一键幂等更新。
     */
    @Test
    void upsertsKnowledgeUsageFactsAndRunHitState() {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        AgentRunRepository repository = new AgentRunRepository(jdbcClient);
        long runId = repository.createRun(
                1L,
                "DRAFT",
                2L,
                "request-knowledge",
                "{\"message\":\"问题\"}");
        repository.startNode(runId, 1, "knowledge", "KNOWLEDGE", "{}");

        repository.saveKnowledgeUsages(
                runId,
                "knowledge",
                List.of(new KnowledgeUsageRecord(
                        1L,
                        8,
                        3,
                        1,
                        new BigDecimal("0.810000"),
                        "RERANK",
                        true)));
        repository.saveKnowledgeUsages(
                runId,
                "knowledge",
                List.of(new KnowledgeUsageRecord(
                        1L,
                        9,
                        4,
                        2,
                        new BigDecimal("0.910000"),
                        "RERANK",
                        true)));
        repository.updateKnowledgeHit(runId);

        repository.startNode(runId, 2, "knowledge-empty", "KNOWLEDGE", "{}");
        repository.saveKnowledgeUsages(
                runId,
                "knowledge-empty",
                List.of(new KnowledgeUsageRecord(
                        1L,
                        5,
                        0,
                        0,
                        null,
                        null,
                        false)));
        repository.updateKnowledgeHit(runId);

        assertThat(jdbcClient.sql(
                                """
                                SELECT count(*)
                                FROM agent_run_knowledge_usage
                                WHERE run_id = :runId
                                """)
                        .param("runId", runId)
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
        assertThat(jdbcClient.sql(
                                """
                                SELECT retrieved_count, hit_count, citation_count,
                                       maximum_score, used_in_answer
                                FROM agent_run_knowledge_usage
                                WHERE run_id = :runId
                                  AND run_node_id = (
                                      SELECT id
                                      FROM agent_run_node
                                      WHERE run_id = :runId
                                        AND node_id = 'knowledge'
                                  )
                                """)
                        .param("runId", runId)
                        .query((resultSet, rowNumber) -> List.of(
                                resultSet.getInt("retrieved_count"),
                                resultSet.getInt("hit_count"),
                                resultSet.getInt("citation_count"),
                                resultSet.getBigDecimal("maximum_score"),
                                resultSet.getBoolean("used_in_answer")))
                        .single())
                .containsExactly(
                        9,
                        4,
                        2,
                        new BigDecimal("0.910000"),
                        true);
        assertThat(jdbcClient.sql(
                                "SELECT knowledge_hit FROM agent_run WHERE id = :runId")
                        .param("runId", runId)
                        .query(Boolean.class)
                        .single())
                .isTrue();
    }

    /**
     * 验证意图、知识命中、兜底和模型调用事实可以持久化回读。
     */
    @Test
    void persistsRoutingFallbackAndModelUsageFacts() {
        AgentRunRepository repository = new AgentRunRepository(JdbcClient.create(dataSource));
        long runId = repository.createRun(
                1L,
                "DRAFT",
                2L,
                "request-routing",
                "{\"message\":\"问题\"}");

        repository.updateRoutingFacts(
                runId,
                "PAYROLL",
                "HYBRID",
                "KNOWLEDGE_QA");
        repository.updateKnowledgeHit(runId);
        repository.updateFallbackApplied(runId, true);
        repository.incrementModelCallCount(runId);
        repository.incrementModelCallCount(runId);

        assertThat(repository.findRun(runId)).get()
                .satisfies(run -> {
                    assertThat(run.intentCode()).isEqualTo("PAYROLL");
                    assertThat(run.intentMethod()).isEqualTo("HYBRID");
                    assertThat(run.routeTarget()).isEqualTo("KNOWLEDGE_QA");
                    assertThat(run.knowledgeHit()).isFalse();
                    assertThat(run.fallbackApplied()).isTrue();
                    assertThat(run.modelCallCount()).isEqualTo(2);
                });
    }

    /**
     * 验证失败的 LLM 节点会计入模型失败统计。
     */
    @Test
    void countsFailedLlmNodeAsModelFailure() {
        AgentRunRepository repository =
                new AgentRunRepository(JdbcClient.create(dataSource));
        long runId = repository.createRun(
                1L,
                "DRAFT",
                2L,
                "request-model-failure",
                "{\"message\":\"问题\"}");
        repository.startNode(runId, 1, "llm", "LLM", "{}");
        repository.failNode(
                runId,
                "llm",
                "workflow-node-failed",
                "模型调用失败",
                10L);
        repository.failRun(
                runId,
                "llm",
                "workflow-node-failed",
                "模型调用失败",
                12L);

        var contribution = repository.findOperationTasks(
                new OperationTaskQuery(
                        "AGENT_RUN",
                        null,
                        null,
                        null,
                        20));

        assertThat(contribution.modelFailureCount()).isEqualTo(1L);
    }

    /**
     * 验证模型成功后发生的工具失败不计入模型失败统计。
     */
    @Test
    void excludesToolFailureAfterSuccessfulModelCall() {
        AgentRunRepository repository =
                new AgentRunRepository(JdbcClient.create(dataSource));
        long runId = repository.createRun(
                1L,
                "DRAFT",
                2L,
                "request-tool-failure",
                "{\"message\":\"问题\"}");
        repository.startNode(runId, 1, "llm", "LLM", "{}");
        repository.completeNode(runId, "llm", "{\"output\":\"回答\"}", 8L);
        repository.incrementModelCallCount(runId);
        repository.startNode(runId, 2, "tool", "HTTP_TOOL", "{}");
        repository.failNode(
                runId,
                "tool",
                "workflow-node-failed",
                "HTTP 工具执行失败",
                9L);
        repository.failRun(
                runId,
                "tool",
                "workflow-node-failed",
                "HTTP 工具执行失败",
                18L);

        var contribution = repository.findOperationTasks(
                new OperationTaskQuery(
                        "AGENT_RUN",
                        null,
                        null,
                        null,
                        20));

        assertThat(contribution.modelFailureCount()).isZero();
    }

    /**
     * 执行根目录中的一份迁移 SQL。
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
        executeMigration(connection, "V13__add_channels_and_open_platform.sql");
        executeMigration(connection, "V14__add_quality_evaluation_and_customer_service.sql");
        executeMigration(connection, "V15__add_operations_storage_and_archive.sql");
    }

    /**
     * 写入运行记录外键所需的模型和 Agent。
     *
     * @param jdbcClient JDBC 客户端
     */
    private static void seedAgent(JdbcClient jdbcClient) {
        Integer count = jdbcClient.sql("SELECT count(*) FROM agent_definition")
                .query(Integer.class)
                .single();
        if (count > 0) {
            return;
        }
        jdbcClient.sql(
                        """
                        INSERT INTO sys_ai_provider (
                            name, provider_type, base_url, encrypted_api_key
                        )
                        VALUES ('测试供应商', 'OPENAI_COMPATIBLE',
                                'https://example.com/v1', 'encrypted')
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
                            provider_id, name, capability, model_name,
                            embedding_dimension
                        )
                        VALUES (
                            1, '向量模型', 'EMBEDDING',
                            'embedding-model', 1024
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_base (
                            name, embedding_model_config_id
                        )
                        VALUES ('测试知识库', 2)
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_definition (
                            name, model_config_id, system_prompt, draft_version
                        )
                        VALUES ('测试 Agent', 1, '回答问题', 2)
                        """)
                .update();
    }
}
