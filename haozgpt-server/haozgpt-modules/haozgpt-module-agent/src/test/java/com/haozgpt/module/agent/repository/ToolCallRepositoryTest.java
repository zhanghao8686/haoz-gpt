package com.haozgpt.module.agent.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.module.agent.repository.ToolCallRepository.ConfirmationResolution;
import com.haozgpt.module.agent.repository.ToolCallRepository.ToolCallAuditQuery;
import com.haozgpt.module.agent.repository.ToolCallRepository.ToolCallAuditRecord;
import com.haozgpt.module.agent.repository.ToolCallRepository.ToolCallCreateCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

class ToolCallRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.6-pg17"));
    private static final Path PROJECT_ROOT =
            Path.of(System.getProperty("basedir"), "..", "..", "..")
                    .toAbsolutePath()
                    .normalize();
    private static DataSource dataSource;

    private JdbcClient jdbcClient;
    private ToolCallRepository repository;
    private TestReferences references;

    /**
     * 启动 PostgreSQL 并执行工具调用仓储依赖的迁移。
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
     * 清理旧数据并为每项测试创建独立的外键数据。
     */
    @BeforeEach
    void prepareReferences() {
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        TRUNCATE
                            agent_tool_call,
                            agent_run_node,
                            agent_run,
                            agent_conversation,
                            agent_tool,
                            agent_definition,
                            sys_model_config,
                            sys_ai_provider
                        RESTART IDENTITY CASCADE
                        """)
                .update();
        references = seedReferences(jdbcClient);
        repository = new ToolCallRepository(jdbcClient);
    }

    /**
     * 验证同意和拒绝都只会原子接受第一次决定。
     */
    @Test
    void resolvesApprovalAndRejectionOnlyOnce() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        long approvalCallId = repository.create(waitingCommand(
                "approve-digest",
                now.plusMinutes(5)));
        long rejectionCallId = repository.create(waitingCommand(
                "reject-digest",
                now.plusMinutes(5)));

        ConfirmationResolution approved = repository.resolveConfirmation(
                approvalCallId,
                "approve-digest",
                "APPROVE",
                now);
        ConfirmationResolution repeatedApproval = repository.resolveConfirmation(
                approvalCallId,
                "approve-digest",
                "APPROVE",
                now);
        ConfirmationResolution rejected = repository.resolveConfirmation(
                rejectionCallId,
                "reject-digest",
                "REJECT",
                now);

        assertThat(approved).isEqualTo(new ConfirmationResolution(
                approvalCallId,
                "APPROVED",
                "PENDING",
                true));
        assertThat(repeatedApproval).isEqualTo(new ConfirmationResolution(
                approvalCallId,
                "APPROVED",
                "PENDING",
                false));
        assertThat(rejected).isEqualTo(new ConfirmationResolution(
                rejectionCallId,
                "REJECTED",
                "REJECTED",
                true));
    }

    /**
     * 验证多个线程同时确认时只有一个请求会被接受。
     */
    @Test
    void acceptsOnlyOneConcurrentConfirmation() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        long toolCallId = repository.create(waitingCommand(
                "concurrent-digest",
                now.plusMinutes(5)));
        int taskCount = 8;
        CountDownLatch ready = new CountDownLatch(taskCount);
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ConfirmationResolution>> futures = new ArrayList<>();
            for (int index = 0; index < taskCount; index++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return repository.resolveConfirmation(
                            toolCallId,
                            "concurrent-digest",
                            "APPROVE",
                            now);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<ConfirmationResolution> resolutions = new ArrayList<>();
            for (Future<ConfirmationResolution> future : futures) {
                resolutions.add(future.get(10, TimeUnit.SECONDS));
            }
            assertThat(resolutions).filteredOn(ConfirmationResolution::accepted).hasSize(1);
            assertThat(resolutions)
                    .extracting(ConfirmationResolution::confirmationStatus)
                    .containsOnly("APPROVED");
        }
    }

    /**
     * 验证已到确认截止时间的调用会转为过期终态。
     */
    @Test
    void expiresConfirmationAfterDeadline() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        long toolCallId = repository.create(waitingCommand(
                "expired-digest",
                now.minusSeconds(1)));

        ConfirmationResolution resolution = repository.resolveConfirmation(
                toolCallId,
                "expired-digest",
                "APPROVE",
                now);

        assertThat(resolution).isEqualTo(new ConfirmationResolution(
                toolCallId,
                "EXPIRED",
                "EXPIRED",
                false));
    }

    /**
     * 验证等待确认的调用取消后不会再次改变状态。
     */
    @Test
    void cancelsWaitingConfirmationOnlyOnce() {
        long toolCallId = repository.create(waitingCommand(
                "cancel-digest",
                OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5)));

        repository.markCancelled(toolCallId);
        repository.markCancelled(toolCallId);

        assertThat(findStatuses(toolCallId)).containsExactly("CANCELLED", "CANCELLED");
    }

    /**
     * 验证待执行工具只能被一个执行线程领取。
     */
    @Test
    void marksPendingCallRunningOnlyOnce() {
        long toolCallId = repository.create(pendingCommand("running-request"));

        assertThat(repository.markRunning(toolCallId)).isTrue();
        assertThat(repository.markRunning(toolCallId)).isFalse();
        assertThat(findStatuses(toolCallId)).containsExactly("RUNNING", "NOT_REQUIRED");
        assertThat(jdbcClient.sql(
                                """
                                SELECT security_status
                                FROM agent_tool_call
                                WHERE id = :toolCallId
                                """)
                        .param("toolCallId", toolCallId)
                        .query(String.class)
                        .single())
                .isEqualTo("ALLOWED");
    }

    /**
     * 验证同一运行并发创建工具调用时序号仍连续且唯一。
     */
    @Test
    void assignsUniqueSequencesForConcurrentCallsInSameRun() throws Exception {
        int taskCount = 12;
        CountDownLatch ready = new CountDownLatch(taskCount);
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Long>> futures = new ArrayList<>();
            for (int index = 0; index < taskCount; index++) {
                String requestId = "concurrent-request-" + index;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return repository.create(pendingCommand(requestId));
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<Long> future : futures) {
                assertThat(future.get(10, TimeUnit.SECONDS)).isPositive();
            }
        }

        assertThat(jdbcClient.sql(
                                """
                                SELECT call_sequence
                                FROM agent_tool_call
                                WHERE run_id = :runId
                                ORDER BY call_sequence
                                """)
                        .param("runId", references.runId())
                        .query(Integer.class)
                        .list())
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
    }

    /**
     * 验证管理审计支持全部筛选条件、总数和稳定分页。
     */
    @Test
    void pagesAndFiltersManagementAuditRecords() {
        TestReferences alternate = seedAlternateReferences(jdbcClient);
        OffsetDateTime createdFrom = OffsetDateTime.parse("2026-08-20T10:00:00Z");
        OffsetDateTime matchingTime = OffsetDateTime.parse("2026-08-20T11:00:00Z");
        OffsetDateTime createdTo = OffsetDateTime.parse("2026-08-20T12:00:00Z");
        long firstMatchingId = insertAuditCall(
                references,
                references.toolId(),
                references.conversationId(),
                "SUCCEEDED",
                "ALLOWED",
                200,
                matchingTime,
                "matching-first");
        long secondMatchingId = insertAuditCall(
                references,
                references.toolId(),
                references.conversationId(),
                "SUCCEEDED",
                "ALLOWED",
                200,
                matchingTime,
                "matching-second");
        insertAuditCall(
                references,
                references.toolId(),
                references.conversationId(),
                "SUCCEEDED",
                "ALLOWED",
                200,
                createdFrom.minusSeconds(1),
                "different-time");
        insertAuditCall(
                references,
                references.toolId(),
                references.conversationId(),
                "SUCCEEDED",
                "ALLOWED",
                200,
                createdTo.plusSeconds(1),
                "different-late-time");
        insertAuditCall(
                alternate,
                references.toolId(),
                references.conversationId(),
                "SUCCEEDED",
                "ALLOWED",
                200,
                matchingTime,
                "different-agent");
        insertAuditCall(
                references,
                alternate.toolId(),
                references.conversationId(),
                "SUCCEEDED",
                "ALLOWED",
                200,
                matchingTime,
                "different-tool");
        insertAuditCall(
                references,
                references.toolId(),
                alternate.conversationId(),
                "SUCCEEDED",
                "ALLOWED",
                200,
                matchingTime,
                "different-conversation");
        insertAuditCall(
                references,
                references.toolId(),
                references.conversationId(),
                "FAILED",
                "ALLOWED",
                200,
                matchingTime,
                "different-call-status");
        insertAuditCall(
                references,
                references.toolId(),
                references.conversationId(),
                "SUCCEEDED",
                "BLOCKED",
                200,
                matchingTime,
                "different-security-status");
        insertAuditCall(
                references,
                references.toolId(),
                references.conversationId(),
                "SUCCEEDED",
                "ALLOWED",
                503,
                matchingTime,
                "different-http-status");

        ToolCallAuditQuery firstPageQuery = new ToolCallAuditQuery(
                createdFrom,
                createdTo,
                references.agentId(),
                references.toolId(),
                references.conversationId(),
                "SUCCEEDED",
                "ALLOWED",
                200,
                0,
                1);
        var firstPage = repository.findAuditPage(firstPageQuery);
        var secondPage = repository.findAuditPage(new ToolCallAuditQuery(
                createdFrom,
                createdTo,
                references.agentId(),
                references.toolId(),
                references.conversationId(),
                "SUCCEEDED",
                "ALLOWED",
                200,
                1,
                1));
        var allRecords = repository.findAuditPage(new ToolCallAuditQuery(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                0,
                20));

        assertThat(firstPage.total()).isEqualTo(2);
        assertThat(firstPage.items())
                .extracting(ToolCallAuditRecord::id)
                .containsExactly(secondMatchingId);
        assertThat(secondPage.total()).isEqualTo(2);
        assertThat(secondPage.items())
                .extracting(ToolCallAuditRecord::id)
                .containsExactly(firstMatchingId);
        assertThat(allRecords.total()).isEqualTo(10);
        assertThat(allRecords.items()).hasSize(10);
        assertThat(firstPage.items()).singleElement().satisfies(record -> {
            assertThat(record.agentId()).isEqualTo(references.agentId());
            assertThat(record.agentName()).isEqualTo("工具调用测试 Agent");
            assertThat(record.runId()).isEqualTo(references.runId());
            assertThat(record.nodeId()).isEqualTo("tool-node");
            assertThat(record.conversationId()).isEqualTo(references.conversationId());
            assertThat(record.toolId()).isEqualTo(references.toolId());
            assertThat(record.toolName()).isEqualTo("当前时间");
            assertThat(record.requestId()).isEqualTo("matching-second");
            assertThat(record.traceId()).isEqualTo("trace-matching-second");
            assertThat(record.callStatus()).isEqualTo("SUCCEEDED");
            assertThat(record.confirmationStatus()).isEqualTo("NOT_REQUIRED");
            assertThat(record.securityStatus()).isEqualTo("ALLOWED");
            assertThat(record.httpStatus()).isEqualTo(200);
            assertThat(record.requestSummary()).contains("\"message\"");
            assertThat(record.responseSummary()).contains("\"ok\"");
            assertThat(record.durationMs()).isEqualTo(25L);
            assertThat(record.createdAt()).isEqualTo(matchingTime);
        });
    }

    /**
     * 创建一条等待人工确认的工具调用命令。
     *
     * @param tokenDigest 确认凭证摘要
     * @param expiresAt 确认截止时间
     * @return 创建命令
     */
    private ToolCallCreateCommand waitingCommand(
            String tokenDigest,
            OffsetDateTime expiresAt) {
        return new ToolCallCreateCommand(
                references.runId(),
                "tool-node",
                references.conversationId(),
                references.toolId(),
                "request-" + tokenDigest,
                "trace-" + tokenDigest,
                "WAITING_CONFIRMATION",
                "PENDING",
                "HIGH",
                "{\"message\":\"***\"}",
                tokenDigest,
                expiresAt);
    }

    /**
     * 创建一条无需人工确认的工具调用命令。
     *
     * @param requestId 请求标识
     * @return 创建命令
     */
    private ToolCallCreateCommand pendingCommand(String requestId) {
        return new ToolCallCreateCommand(
                references.runId(),
                "tool-node",
                references.conversationId(),
                references.toolId(),
                requestId,
                "trace-" + requestId,
                "PENDING",
                "NOT_REQUIRED",
                "LOW",
                "{\"message\":\"***\"}",
                null,
                null);
    }

    /**
     * 查询工具调用和确认状态。
     *
     * @param toolCallId 工具调用主键
     * @return 调用状态和确认状态
     */
    private List<String> findStatuses(long toolCallId) {
        return jdbcClient.sql(
                        """
                        SELECT call_status, confirmation_status
                        FROM agent_tool_call
                        WHERE id = :toolCallId
                        """)
                .param("toolCallId", toolCallId)
                .query((resultSet, rowNumber) -> List.of(
                        resultSet.getString("call_status"),
                        resultSet.getString("confirmation_status")))
                .single();
    }

    /**
     * 创建审计筛选所需的另一组 Agent、工具、会话和运行。
     *
     * @param jdbcClient JDBC 客户端
     * @return 另一组测试外键
     */
    private static TestReferences seedAlternateReferences(JdbcClient jdbcClient) {
        long modelId = jdbcClient.sql("SELECT id FROM sys_model_config ORDER BY id LIMIT 1")
                .query(Long.class)
                .single();
        long agentId = jdbcClient.sql(
                        """
                        INSERT INTO agent_definition (
                            name, model_config_id, system_prompt, draft_version
                        )
                        VALUES (
                            '另一工具调用 Agent',
                            :modelId,
                            '回答问题',
                            1
                        )
                        RETURNING id
                        """)
                .param("modelId", modelId)
                .query(Long.class)
                .single();
        long toolId = jdbcClient.sql(
                        """
                        INSERT INTO agent_tool (
                            name, tool_type, builtin_code,
                            request_headers, parameter_schema,
                            request_body_template, config_json,
                            risk_level, default_confirmation_policy
                        )
                        VALUES (
                            '日期工具',
                            'BUILTIN',
                            'current_date_test',
                            '{}'::JSONB,
                            '{}'::JSONB,
                            '{}'::JSONB,
                            '{}'::JSONB,
                            'LOW',
                            'NONE'
                        )
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        long conversationId = jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version, session_id
                        )
                        VALUES (
                            :agentId, 'DRAFT', 1, 'alternate-tool-call-session'
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .query(Long.class)
                .single();
        long runId = jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version,
                            request_id, conversation_id, input_summary
                        )
                        VALUES (
                            :agentId, 'DRAFT', 1,
                            'alternate-tool-call-run',
                            :conversationId,
                            '{}'::JSONB
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("conversationId", conversationId)
                .query(Long.class)
                .single();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run_node (
                            run_id, sequence_no, node_id, node_type, input_summary
                        )
                        VALUES (
                            :runId, 1, 'tool-node', 'TOOL', '{}'::JSONB
                        )
                        """)
                .param("runId", runId)
                .update();
        return new TestReferences(agentId, toolId, conversationId, runId);
    }

    /**
     * 插入一条字段可控的工具调用审计记录。
     *
     * @param callReferences 调用所属运行和节点
     * @param toolId 工具主键
     * @param conversationId 会话主键
     * @param callStatus 调用状态
     * @param securityStatus 安全状态
     * @param httpStatus HTTP 状态
     * @param createdAt 创建时间
     * @param requestId 请求标识
     * @return 工具调用主键
     */
    private long insertAuditCall(
            TestReferences callReferences,
            long toolId,
            long conversationId,
            String callStatus,
            String securityStatus,
            int httpStatus,
            OffsetDateTime createdAt,
            String requestId) {
        long toolCallId = repository.create(new ToolCallCreateCommand(
                callReferences.runId(),
                "tool-node",
                conversationId,
                toolId,
                requestId,
                "trace-" + requestId,
                callStatus,
                "NOT_REQUIRED",
                "LOW",
                "{\"message\":\"***\"}",
                null,
                null));
        jdbcClient.sql(
                        """
                        UPDATE agent_tool_call
                        SET security_status = :securityStatus,
                            http_status = :httpStatus,
                            response_summary = '{"ok":true}'::JSONB,
                            started_at = :createdAt,
                            completed_at = :createdAt,
                            duration_ms = 25,
                            created_at = :createdAt
                        WHERE id = :toolCallId
                        """)
                .param("securityStatus", securityStatus)
                .param("httpStatus", httpStatus)
                .param("createdAt", createdAt)
                .param("toolCallId", toolCallId)
                .update();
        return toolCallId;
    }

    /**
     * 写入工具调用所需的模型、Agent、会话、运行、节点和工具。
     *
     * @param jdbcClient JDBC 客户端
     * @return 测试外键
     */
    private static TestReferences seedReferences(JdbcClient jdbcClient) {
        long providerId = jdbcClient.sql(
                        """
                        INSERT INTO sys_ai_provider (
                            name, provider_type, base_url, encrypted_api_key
                        )
                        VALUES (
                            '工具调用测试供应商',
                            'OPENAI_COMPATIBLE',
                            'https://example.com/v1',
                            'encrypted'
                        )
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        long modelId = jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name
                        )
                        VALUES (
                            :providerId,
                            '工具调用测试模型',
                            'CHAT',
                            'chat-model'
                        )
                        RETURNING id
                        """)
                .param("providerId", providerId)
                .query(Long.class)
                .single();
        long agentId = jdbcClient.sql(
                        """
                        INSERT INTO agent_definition (
                            name, model_config_id, system_prompt, draft_version
                        )
                        VALUES (
                            '工具调用测试 Agent',
                            :modelId,
                            '回答问题',
                            1
                        )
                        RETURNING id
                        """)
                .param("modelId", modelId)
                .query(Long.class)
                .single();
        long toolId = jdbcClient.sql(
                        """
                        INSERT INTO agent_tool (
                            name, tool_type, builtin_code,
                            request_headers, parameter_schema,
                            request_body_template, config_json,
                            risk_level, default_confirmation_policy
                        )
                        VALUES (
                            '当前时间',
                            'BUILTIN',
                            'current_time_test',
                            '{}'::JSONB,
                            '{}'::JSONB,
                            '{}'::JSONB,
                            '{}'::JSONB,
                            'LOW',
                            'NONE'
                        )
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        long conversationId = jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version, session_id
                        )
                        VALUES (
                            :agentId, 'DRAFT', 1, 'tool-call-session'
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .query(Long.class)
                .single();
        long runId = jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version,
                            request_id, conversation_id, input_summary
                        )
                        VALUES (
                            :agentId, 'DRAFT', 1,
                            'tool-call-run', :conversationId, '{}'::JSONB
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("conversationId", conversationId)
                .query(Long.class)
                .single();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run_node (
                            run_id, sequence_no, node_id, node_type, input_summary
                        )
                        VALUES (
                            :runId, 1, 'tool-node', 'TOOL', '{}'::JSONB
                        )
                        """)
                .param("runId", runId)
                .update();
        return new TestReferences(agentId, toolId, conversationId, runId);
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
    }

    private record TestReferences(
            long agentId,
            long toolId,
            long conversationId,
            long runId) {
    }
}
