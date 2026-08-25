package com.haozgpt.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Savepoint;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(properties = {
    "haozgpt.security.master-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
    "haozgpt.security.public-origin=http://localhost:5173",
    "haozgpt.system.admin.initialize=false",
    "haozgpt.storage.access-key=test-access-key",
    "haozgpt.storage.secret-key=test-secret-key"
})
class DatabaseMigrationTest {

    private static final String PGVECTOR_IMAGE = "pgvector/pgvector:0.8.6-pg17";
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));
    private static final Path MIGRATION_DIRECTORY =
            Path.of(System.getProperty("basedir"), "..", "..", "db", "migration")
                    .toAbsolutePath()
                    .normalize();
    private static final Set<String> SYSTEM_TABLES = Set.of(
            "sys_user",
            "sys_ai_provider",
            "sys_model_config",
            "sys_audit_log",
            "sys_api_key",
            "sys_api_usage_window",
            "sys_api_idempotency_record",
            "sys_open_api_access_log",
            "sys_webhook_subscription",
            "sys_webhook_delivery",
            "sys_external_service_config",
            "sys_operation_task",
            "sys_storage_scan",
            "sys_storage_issue",
            "sys_storage_cleanup_request",
            "sys_archive_policy",
            "sys_archive_batch",
            "sys_archive_item");
    private static final Set<String> KNOWLEDGE_TABLES = Set.of(
            "knowledge_base",
            "knowledge_document",
            "knowledge_chunk",
            "knowledge_chunk_index",
            "knowledge_qa_pair",
            "knowledge_job",
            "knowledge_index_version",
            "vector_record",
            "knowledge_import_batch",
            "knowledge_import_file",
            "knowledge_import_preview_item",
            "knowledge_import_job");
    private static final Set<String> AGENT_TABLES = Set.of(
            "agent_definition",
            "agent_draft_knowledge_base",
            "agent_workflow_draft",
            "agent_tool",
            "agent_skill",
            "agent_draft_tool",
            "agent_draft_skill",
            "agent_run",
            "agent_run_node",
            "agent_publication",
            "agent_api_token",
            "agent_conversation",
            "agent_message",
            "agent_conversation_draft",
            "agent_intent_route",
            "agent_tool_call",
            "agent_run_knowledge_usage",
            "agent_channel",
            "agent_channel_knowledge_base",
            "agent_channel_reply_delivery",
            "agent_message_feedback",
            "agent_evaluation_dataset",
            "agent_evaluation_sample",
            "agent_evaluation_run",
            "agent_evaluation_result",
            "agent_quality_task",
            "conversation_service_record",
            "agent_message_attachment");

    static {
        POSTGRES.start();
    }

    @Autowired
    private DataSource dataSource;

    /**
     * 将测试数据库连接注入 Spring Boot 数据源。
     *
     * @param registry 动态配置注册器
     */
    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    /**
     * 验证 Spring Boot 启动时会自动执行首批 Flyway 迁移。
     */
    @Test
    void migratesSystemFoundationWithCommentsAndConstraints() throws Exception {
        assertThat(Files.isDirectory(MIGRATION_DIRECTORY))
                .as("Flyway 迁移目录应存在：%s", MIGRATION_DIRECTORY)
                .isTrue();

        try (Connection connection = dataSource.getConnection()) {
            assertFlywayHistory(connection);
            assertDatabaseExtensions(connection);
            assertSystemTablesAndComments(connection);
            assertDatabaseConstraints(connection);
            assertKnowledgeAndAgentIndexes(connection);
            assertPlatformExperienceMigration(connection);
            assertConversationAgentKnowledgeMigration(connection);
            assertAgentOrchestrationMigration(connection);
            assertChannelsAndOpenPlatformMigration(connection);
            assertQualityAndCustomerServiceMigration(connection);
            assertOperationsStorageArchiveMigration(connection);
            assertNoInitialBusinessData(connection);
        }
    }

    /**
     * 验证知识任务阶段必须与任务类型匹配，并保留各类型的完成终态。
     */
    @Test
    void rejectsKnowledgeJobStagesThatDoNotBelongToTheJobType() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            KnowledgeFixture fixture = createKnowledgeFixture(connection);

            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO knowledge_job (
                        document_id, job_type, stage, index_version
                    )
                    VALUES (%d, 'DELETE_DOCUMENT', 'PARSING', 10)
                    """
                            .formatted(fixture.documentId()),
                    "ck_knowledge_job_stage");
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO knowledge_job (
                        document_id, job_type, stage, index_version
                    )
                    VALUES (%d, 'PROCESS_DOCUMENT', 'CLEANING_VECTOR', 11)
                    """
                            .formatted(fixture.documentId()),
                    "ck_knowledge_job_stage");
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO knowledge_job (
                        document_id, job_type, stage, index_version,
                        target_embedding_model_config_id
                    )
                    VALUES (%d, 'REBUILD_INDEX', 'CLEANING_DATABASE', 12, %d)
                    """
                            .formatted(
                                    fixture.documentId(),
                                    fixture.embeddingModelConfigId()),
                    "ck_knowledge_job_stage");

            assertThat(executeUpdate(
                            connection,
                            """
                            INSERT INTO knowledge_job (
                                document_id, job_type, stage, index_version
                            )
                            VALUES (%d, 'DELETE_DOCUMENT', 'COMPLETED', 13)
                            """
                                    .formatted(fixture.documentId())))
                    .isOne();
            assertThat(executeUpdate(
                            connection,
                            """
                            INSERT INTO knowledge_job (
                                document_id, job_type, stage, index_version
                            )
                            VALUES (%d, 'PROCESS_DOCUMENT', 'COMPLETED', 14)
                            """
                                    .formatted(fixture.documentId())))
                    .isOne();
            assertThat(executeUpdate(
                            connection,
                            """
                            INSERT INTO knowledge_job (
                                document_id, job_type, stage, index_version,
                                target_embedding_model_config_id
                            )
                            VALUES (%d, 'REBUILD_INDEX', 'COMPLETED', 15, %d)
                            """
                                    .formatted(
                                            fixture.documentId(),
                                            fixture.embeddingModelConfigId())))
                    .isOne();
            connection.rollback();
        }
    }

    /**
     * 验证消息引用只接受 JSON 数组，拒绝 JSON 对象。
     */
    @Test
    void rejectsMessageCitationsThatAreNotJsonArrays() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            long conversationId = createAgentConversationFixture(connection);

            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_message (
                        conversation_id, role, content, citations
                    )
                    VALUES (%d, 'ASSISTANT', '错误引用结构', '{}'::JSONB)
                    """
                            .formatted(conversationId),
                    "ck_agent_message_citations_array");
            assertThat(executeUpdate(
                            connection,
                            """
                            INSERT INTO agent_message (
                                conversation_id, role, content, citations
                            )
                            VALUES (%d, 'ASSISTANT', '数组引用结构', '[]'::JSONB)
                            """
                                    .formatted(conversationId)))
                    .isOne();
            connection.rollback();
        }
    }

    /**
     * 验证带历史数据的 V9 数据库升级到 V10 后仍保留旧数据并填充兼容默认值。
     */
    @Test
    void preservesHistoricalDataWhenMigratingFromV9ToV10() throws Exception {
        PostgreSQLContainer historicalPostgres =
                new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));
        historicalPostgres.start();
        try {
            migrateDatabase(historicalPostgres, "9");
            HistoricalV9Fixture fixture;
            try (Connection connection = historicalPostgres.createConnection("")) {
                fixture = createHistoricalV9Fixture(connection);
            }

            migrateDatabase(historicalPostgres, null);
            try (Connection connection = historicalPostgres.createConnection("")) {
                Map<String, String> conversationValues = queryPairs(
                        connection,
                        """
                        SELECT 'owner_user_id', owner_user_id::TEXT
                        FROM agent_conversation
                        WHERE id = %d
                        UNION ALL
                        SELECT 'title', title
                        FROM agent_conversation
                        WHERE id = %d
                        """
                                .formatted(fixture.conversationId(), fixture.conversationId()));
                assertThat(conversationValues)
                        .containsEntry("owner_user_id", null)
                        .containsEntry("title", "新对话");

                Map<String, String> messageValues = queryPairs(
                        connection,
                        """
                        SELECT 'run_id', run_id::TEXT
                        FROM agent_message
                        WHERE id = %d
                        UNION ALL
                        SELECT 'citations', citations::TEXT
                        FROM agent_message
                        WHERE id = %d
                        """
                                .formatted(fixture.messageId(), fixture.messageId()));
                assertThat(messageValues)
                        .containsEntry("run_id", null)
                        .containsEntry("citations", "[]");

                Map<String, String> jobValues = queryPairs(
                        connection,
                        """
                        SELECT job_type,
                               stage || '|' || COALESCE(
                                   target_embedding_model_config_id::TEXT,
                                   'NULL'
                               )
                        FROM knowledge_job
                        WHERE id IN (%d, %d)
                        ORDER BY job_type
                        """
                                .formatted(
                                        fixture.processJobId(),
                                        fixture.rebuildJobId()));
                assertThat(jobValues)
                        .containsEntry("PROCESS_DOCUMENT", "CHUNKING|NULL")
                        .containsEntry(
                                "REBUILD_INDEX",
                                "COMPLETED|" + fixture.embeddingModelConfigId());
            }
        } finally {
            historicalPostgres.stop();
        }
    }

    /**
     * 验证 V12 会拒绝重复默认路由、非法工具配置、重复确认凭证和重复知识使用事实。
     */
    @Test
    void rejectsInvalidAgentOrchestrationFacts() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            AgentOrchestrationFixture fixture = createAgentOrchestrationFixture(connection);

            assertThat(executeUpdate(
                            connection,
                            """
                            INSERT INTO agent_intent_route (
                                agent_id, intent_code, name, target_type, default_route
                            )
                            VALUES (%d, 'default-route', '默认路由', 'KNOWLEDGE_QA', TRUE)
                            """
                                    .formatted(fixture.agentId())))
                    .isOne();
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_intent_route (
                        agent_id, intent_code, name, target_type, default_route
                    )
                    VALUES (%d, 'another-default', '重复默认路由', 'SMALL_TALK', TRUE)
                    """
                            .formatted(fixture.agentId()),
                    "uk_agent_intent_route_default");
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_tool (
                        name, tool_type, config_json
                    )
                    VALUES ('缺少编码的内置工具', 'BUILTIN', '{}'::JSONB)
                    """,
                    "ck_agent_tool_type_config");
            assertThat(executeUpdate(
                            connection,
                            """
                            INSERT INTO agent_tool_call (
                                run_id, run_node_id, conversation_id, tool_id,
                                call_sequence, confirmation_token_digest
                            )
                            VALUES (
                                %d, %d, %d, %d, 1,
                                'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'
                            )
                            """
                                    .formatted(
                                            fixture.runId(),
                                            fixture.runNodeId(),
                                            fixture.conversationId(),
                                            fixture.toolId())))
                    .isOne();
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_tool_call (
                        run_id, run_node_id, conversation_id, tool_id,
                        call_sequence, confirmation_token_digest
                    )
                            VALUES (
                                %d, %d, %d, %d, 2,
                                'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'
                            )
                    """
                            .formatted(
                                    fixture.runId(),
                                    fixture.runNodeId(),
                                    fixture.conversationId(),
                                    fixture.toolId()),
                    "uk_agent_tool_call_confirmation_digest");
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_tool_call (
                        run_id, tool_id, call_sequence, call_status
                    )
                    VALUES (%d, %d, 3, 'UNKNOWN')
                    """
                            .formatted(fixture.runId(), fixture.toolId()),
                    "ck_agent_tool_call_status");

            assertThat(executeUpdate(
                            connection,
                            """
                            INSERT INTO agent_run_knowledge_usage (
                                run_id, run_node_id, knowledge_base_id,
                                retrieved_count, hit_count, citation_count
                            )
                            VALUES (%d, %d, %d, 3, 1, 1)
                            """
                                    .formatted(
                                            fixture.runId(),
                                            fixture.runNodeId(),
                                            fixture.knowledgeBaseId())))
                    .isOne();
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_run_knowledge_usage (
                        run_id, run_node_id, knowledge_base_id
                    )
                    VALUES (%d, %d, %d)
                    """
                            .formatted(
                                    fixture.runId(),
                                    fixture.runNodeId(),
                                    fixture.knowledgeBaseId()),
                    "uk_agent_run_knowledge");
            connection.rollback();
        }
    }

    /**
     * 验证带历史 Agent 数据的 V11 数据库升级到 V12 后会填充兼容默认值。
     */
    @Test
    void preservesHistoricalAgentDataWhenMigratingFromV11ToV12() throws Exception {
        PostgreSQLContainer historicalPostgres =
                new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));
        historicalPostgres.start();
        try {
            migrateDatabase(historicalPostgres, "11");
            HistoricalV11Fixture fixture;
            try (Connection connection = historicalPostgres.createConnection("")) {
                fixture = createHistoricalV11Fixture(connection);
            }

            migrateDatabase(historicalPostgres, null);
            try (Connection connection = historicalPostgres.createConnection("")) {
                Map<String, String> agentValues = queryPairs(
                        connection,
                        """
                        SELECT 'enabled', enabled::TEXT
                        FROM agent_definition
                        WHERE id = %d
                        UNION ALL
                        SELECT 'avatar', CONCAT_WS(
                            '|', avatar_storage_type, avatar_bucket, avatar_object_key
                        )
                        FROM agent_definition
                        WHERE id = %d
                        """
                                .formatted(fixture.agentId(), fixture.agentId()));
                assertThat(agentValues)
                        .containsEntry("enabled", "true")
                        .containsEntry("avatar", "");

                Map<String, String> draftValues = queryPairs(
                        connection,
                        """
                        SELECT 'temperature', temperature::TEXT
                        FROM agent_conversation_draft
                        WHERE agent_id = %d
                        UNION ALL
                        SELECT 'context_message_count', context_message_count::TEXT
                        FROM agent_conversation_draft
                        WHERE agent_id = %d
                        UNION ALL
                        SELECT 'top_k', COALESCE(top_k::TEXT, 'NULL')
                        FROM agent_conversation_draft
                        WHERE agent_id = %d
                        UNION ALL
                        SELECT 'sort_strategy', sort_strategy
                        FROM agent_conversation_draft
                        WHERE agent_id = %d
                        UNION ALL
                        SELECT 'intent_routing_enabled', intent_routing_enabled::TEXT
                        FROM agent_conversation_draft
                        WHERE agent_id = %d
                        UNION ALL
                        SELECT 'fallback_policy', fallback_policy
                        FROM agent_conversation_draft
                        WHERE agent_id = %d
                        """
                                .formatted(
                                        fixture.agentId(),
                                        fixture.agentId(),
                                        fixture.agentId(),
                                        fixture.agentId(),
                                        fixture.agentId(),
                                        fixture.agentId()));
                assertThat(draftValues)
                        .containsEntry("temperature", "0.300")
                        .containsEntry("context_message_count", "6")
                        .containsEntry("top_k", "NULL")
                        .containsEntry("sort_strategy", "SCORE")
                        .containsEntry("intent_routing_enabled", "false")
                        .containsEntry("fallback_policy", "KNOWLEDGE_FIRST");

                Map<String, String> bindingValues = queryPairs(
                        connection,
                        """
                        SELECT 'knowledge', enabled::TEXT || '|' || weight::TEXT || '|'
                                   || priority::TEXT || '|' || filter_expression::TEXT
                        FROM agent_draft_knowledge_base
                        WHERE agent_id = %d AND knowledge_base_id = %d
                        UNION ALL
                        SELECT 'tool', confirmation_policy || '|' || tool_order::TEXT
                        FROM agent_draft_tool
                        WHERE agent_id = %d AND tool_id = %d
                        """
                                .formatted(
                                        fixture.agentId(),
                                        fixture.knowledgeBaseId(),
                                        fixture.agentId(),
                                        fixture.toolId()));
                assertThat(bindingValues)
                        .containsEntry("knowledge", "true|1.0000|0|{}")
                        .containsEntry("tool", "INHERIT|0");

                Map<String, String> runValues = queryPairs(
                        connection,
                        """
                        SELECT 'run', COALESCE(trace_id, 'NULL') || '|'
                                   || COALESCE(intent_code, 'NULL') || '|'
                                   || COALESCE(knowledge_hit::TEXT, 'NULL') || '|'
                                   || fallback_applied::TEXT || '|'
                                   || model_call_count::TEXT
                        FROM agent_run
                        WHERE id = %d
                        UNION ALL
                        SELECT 'publication', schema_version::TEXT
                        FROM agent_publication
                        WHERE id = %d
                        """
                                .formatted(fixture.runId(), fixture.publicationId()));
                assertThat(runValues)
                        .containsEntry("run", "NULL|NULL|NULL|false|0")
                        .containsEntry("publication", "1");

                Map<String, String> operationsValues = queryPairs(
                        connection,
                        """
                        SELECT 'import_batch',
                               parser_type || '|'
                                   || COALESCE(parser_service_config_id::TEXT, 'NULL') || '|'
                                   || parser_fallback_policy || '|'
                                   || parser_config_snapshot::TEXT
                        FROM knowledge_import_batch
                        WHERE id = %d
                        UNION ALL
                        SELECT 'document',
                               parser_type || '|'
                                   || COALESCE(parser_service_config_id::TEXT, 'NULL') || '|'
                                   || parser_config_snapshot::TEXT || '|'
                                   || parser_fallback_applied::TEXT
                        FROM knowledge_document
                        WHERE id = %d
                        UNION ALL
                        SELECT 'knowledge_job',
                               status || '|'
                                   || COALESCE(cancel_requested_at::TEXT, 'NULL') || '|'
                                   || COALESCE(cancelled_by_user_id::TEXT, 'NULL') || '|'
                                   || COALESCE(cancel_reason, 'NULL')
                        FROM knowledge_job
                        WHERE id = %d
                        UNION ALL
                        SELECT 'import_job',
                               status || '|'
                                   || COALESCE(cancel_requested_at::TEXT, 'NULL') || '|'
                                   || COALESCE(cancelled_by_user_id::TEXT, 'NULL') || '|'
                                   || COALESCE(cancel_reason, 'NULL')
                        FROM knowledge_import_job
                        WHERE id = %d
                        """
                                .formatted(
                                        fixture.importBatchId(),
                                        fixture.documentId(),
                                        fixture.knowledgeJobId(),
                                        fixture.importJobId()));
                assertThat(operationsValues)
                        .containsEntry("import_batch", "LOCAL|NULL|FAIL|{}")
                        .containsEntry("document", "LOCAL|NULL|{}|false")
                        .containsEntry("knowledge_job", "PENDING|NULL|NULL|NULL")
                        .containsEntry("import_job", "PENDING|NULL|NULL|NULL");
            }
        } finally {
            historicalPostgres.stop();
        }
    }

    /**
     * 验证 V14 升级 V15 时保留历史数据、回填解析器并清理工具敏感请求头。
     */
    @Test
    void preservesAndSanitizesHistoricalDataWhenMigratingFromV14ToV15() throws Exception {
        PostgreSQLContainer historicalPostgres =
                new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));
        historicalPostgres.start();
        try {
            migrateDatabase(historicalPostgres, "14");
            HistoricalV11Fixture fixture;
            try (Connection connection = historicalPostgres.createConnection("")) {
                fixture = createHistoricalV11Fixture(connection);
                executeUpdate(
                        connection,
                        """
                        UPDATE agent_tool
                        SET request_headers = '{
                              "Authorization": "Bearer legacy-secret",
                              "X-API-Key": "legacy-api-key",
                              "X-Access-Key": "legacy-access-key",
                              "X-Secret-Key": "legacy-secret-key",
                              "Client-Credential": "legacy-credential",
                              "Database-Password": "legacy-password",
                              "Client-Secret": "legacy-client-secret",
                              "Session-Token": "legacy-token",
                              "Session-Cookie": "legacy-cookie",
                              "X-Trace-Id": "trace-1"
                            }'::JSONB,
                            status = 'ENABLED'
                        WHERE id = %d
                        """
                                .formatted(fixture.toolId()));
            }

            migrateDatabase(historicalPostgres, null);
            try (Connection connection = historicalPostgres.createConnection("")) {
                Map<String, String> values = queryPairs(
                        connection,
                        """
                        SELECT 'import_batch',
                               parser_type || '|'
                                   || COALESCE(parser_service_config_id::TEXT, 'NULL') || '|'
                                   || parser_fallback_policy || '|'
                                   || parser_config_snapshot::TEXT
                        FROM knowledge_import_batch
                        WHERE id = %d
                        UNION ALL
                        SELECT 'document',
                               parser_type || '|'
                                   || COALESCE(parser_service_config_id::TEXT, 'NULL') || '|'
                                   || parser_config_snapshot::TEXT || '|'
                                   || parser_fallback_applied::TEXT
                        FROM knowledge_document
                        WHERE id = %d
                        UNION ALL
                        SELECT 'knowledge_job',
                               status || '|'
                                   || COALESCE(cancel_requested_at::TEXT, 'NULL') || '|'
                                   || COALESCE(cancelled_by_user_id::TEXT, 'NULL') || '|'
                                   || COALESCE(cancel_reason, 'NULL')
                        FROM knowledge_job
                        WHERE id = %d
                        UNION ALL
                        SELECT 'import_job',
                               status || '|'
                                   || COALESCE(cancel_requested_at::TEXT, 'NULL') || '|'
                                   || COALESCE(cancelled_by_user_id::TEXT, 'NULL') || '|'
                                   || COALESCE(cancel_reason, 'NULL')
                        FROM knowledge_import_job
                        WHERE id = %d
                        UNION ALL
                        SELECT 'tool', request_headers::TEXT || '|' || status
                        FROM agent_tool
                        WHERE id = %d
                        """
                                .formatted(
                                        fixture.importBatchId(),
                                        fixture.documentId(),
                                        fixture.knowledgeJobId(),
                                        fixture.importJobId(),
                                        fixture.toolId()));
                assertThat(values)
                        .containsEntry("import_batch", "LOCAL|NULL|FAIL|{}")
                        .containsEntry("document", "LOCAL|NULL|{}|false")
                        .containsEntry("knowledge_job", "PENDING|NULL|NULL|NULL")
                        .containsEntry("import_job", "PENDING|NULL|NULL|NULL")
                        .containsEntry("tool", "{\"X-Trace-Id\": \"trace-1\"}|DISABLED");
            }
        } finally {
            historicalPostgres.stop();
        }
    }

    /**
     * 验证 V12 的旧 Agent Token 和公开入口升级到 V13 后保持兼容。
     */
    @Test
    void preservesLegacyTokensAndPublicEntryWhenMigratingFromV12ToV13() throws Exception {
        PostgreSQLContainer historicalPostgres =
                new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));
        historicalPostgres.start();
        try {
            migrateDatabase(historicalPostgres, "12");
            HistoricalV12OpenPlatformFixture fixture;
            try (Connection connection = historicalPostgres.createConnection("")) {
                fixture = createHistoricalV12OpenPlatformFixture(connection);
            }

            migrateDatabase(historicalPostgres, null);
            try (Connection connection = historicalPostgres.createConnection("")) {
                Map<String, String> migratedKeys = queryPairs(
                        connection,
                        """
                        SELECT legacy_agent_token_id::TEXT,
                               key_prefix || '|' || key_digest || '|' || status || '|'
                                   || scopes::TEXT || '|' || resource_scope::TEXT || '|'
                                   || COALESCE(revoked_at::TEXT, 'NULL')
                        FROM sys_api_key
                        WHERE legacy_agent_token_id IN (%d, %d)
                        """
                                .formatted(
                                        fixture.activeTokenId(),
                                        fixture.revokedTokenId()));
                assertThat(migratedKeys)
                        .containsEntry(
                                String.valueOf(fixture.activeTokenId()),
                                "legacy-active|"
                                        + fixture.activeDigest()
                                        + "|ACTIVE|[\"AGENT_CHAT\"]|{\"agentIds\": ["
                                        + fixture.agentId()
                                        + "]}|NULL");
                assertThat(migratedKeys.get(String.valueOf(fixture.revokedTokenId())))
                        .startsWith(
                                "legacy-revoked|"
                                        + fixture.revokedDigest()
                                        + "|REVOKED|[\"AGENT_CHAT\"]|{\"agentIds\": ["
                                        + fixture.agentId()
                                        + "]}|")
                        .doesNotEndWith("|NULL");

                Map<String, String> compatibilityValues = queryPairs(
                        connection,
                        """
                        SELECT 'channel',
                               channel_type || '|' || publication_mode || '|'
                                   || status || '|' || access_policy
                        FROM agent_channel
                        WHERE agent_id = %d AND channel_key = 'legacy-web-%d'
                        UNION ALL
                        SELECT 'conversation',
                               subject_type || '|' || service_status
                        FROM agent_conversation
                        WHERE id = %d
                        UNION ALL
                        SELECT 'message_sender',
                               COALESCE(sender_user_id::TEXT, 'NULL')
                        FROM agent_message
                        WHERE id = %d
                        UNION ALL
                        SELECT 'run_source',
                               COALESCE(channel_id::TEXT, 'NULL') || '|'
                                   || COALESCE(api_key_id::TEXT, 'NULL')
                        FROM agent_run
                        WHERE id = %d
                        """
                                .formatted(
                                        fixture.agentId(),
                                        fixture.agentId(),
                                        fixture.conversationId(),
                                        fixture.messageId(),
                                        fixture.runId()));
                assertThat(compatibilityValues)
                        .containsEntry("channel", "WEB|CURRENT|ENABLED|ANONYMOUS")
                        .containsEntry("conversation", "ADMIN|BOT")
                        .containsEntry("message_sender", "NULL")
                        .containsEntry("run_source", "NULL|NULL");
            }
        } finally {
            historicalPostgres.stop();
        }
    }

    /**
     * 验证 V13 升级最新结构时不伪造运营事实，并兼容旧取消审计。
     */
    @Test
    void addsQualityTablesWithoutFabricatingHistoricalFacts() throws Exception {
        PostgreSQLContainer historicalPostgres =
                new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));
        historicalPostgres.start();
        try {
            AgentOrchestrationFixture fixture;
            migrateDatabase(historicalPostgres, "13");
            try (Connection connection = historicalPostgres.createConnection("")) {
                fixture = createAgentOrchestrationFixture(connection);
                executeUpdate(
                        connection,
                        """
                        UPDATE agent_run
                        SET cancel_requested_at = CURRENT_TIMESTAMP,
                            cancelled_by_user_id = %d
                        WHERE id = %d
                        """
                                .formatted(fixture.userId(), fixture.runId()));
                executeUpdate(
                        connection,
                        """
                        INSERT INTO agent_message (conversation_id, role, content)
                        VALUES (%d, 'ASSISTANT', 'V13 历史回答')
                        """
                                .formatted(fixture.conversationId()));
            }

            migrateDatabase(historicalPostgres, null);
            try (Connection connection = historicalPostgres.createConnection("")) {
                Set<String> qualityTables = querySingleColumn(
                        connection,
                        """
                        SELECT table_name
                        FROM information_schema.tables
                        WHERE table_schema = 'public'
                          AND table_name IN (
                              'agent_message_feedback',
                              'agent_evaluation_dataset',
                              'agent_evaluation_sample',
                              'agent_evaluation_run',
                              'agent_evaluation_result',
                              'agent_quality_task',
                              'conversation_service_record'
                          )
                        """);
                assertThat(qualityTables)
                        .containsExactlyInAnyOrder(
                                "agent_message_feedback",
                                "agent_evaluation_dataset",
                                "agent_evaluation_sample",
                                "agent_evaluation_run",
                                "agent_evaluation_result",
                                "agent_quality_task",
                                "conversation_service_record");

                Map<String, String> rowCounts = queryPairs(
                        connection,
                        """
                        SELECT 'feedback', count(*)::TEXT FROM agent_message_feedback
                        UNION ALL
                        SELECT 'dataset', count(*)::TEXT FROM agent_evaluation_dataset
                        UNION ALL
                        SELECT 'sample', count(*)::TEXT FROM agent_evaluation_sample
                        UNION ALL
                        SELECT 'evaluation_run', count(*)::TEXT FROM agent_evaluation_run
                        UNION ALL
                        SELECT 'evaluation_result', count(*)::TEXT FROM agent_evaluation_result
                        UNION ALL
                        SELECT 'quality_task', count(*)::TEXT FROM agent_quality_task
                        UNION ALL
                        SELECT 'service_record', count(*)::TEXT
                        FROM conversation_service_record
                        """);
                assertThat(rowCounts.values()).containsOnly("0");

                Map<String, String> cancellationAudit = queryPairs(
                        connection,
                        """
                        SELECT 'reason', COALESCE(cancel_reason, 'NULL')
                        FROM agent_run
                        WHERE id = %d
                        UNION ALL
                        SELECT 'user', COALESCE(cancelled_by_user_id::TEXT, 'NULL')
                        FROM agent_run
                        WHERE id = %d
                        """
                                .formatted(fixture.runId(), fixture.runId()));
                assertThat(cancellationAudit)
                        .containsEntry("reason", "历史版本未记录取消原因")
                        .containsEntry("user", Long.toString(fixture.userId()));

                assertThat(executeUpdate(
                                connection,
                                "DELETE FROM sys_user WHERE id = %d"
                                        .formatted(fixture.userId())))
                        .isOne();
                assertThat(queryPairs(
                                connection,
                                """
                                SELECT 'reason', COALESCE(cancel_reason, 'NULL')
                                FROM agent_run
                                WHERE id = %d
                                UNION ALL
                                SELECT 'user', COALESCE(cancelled_by_user_id::TEXT, 'NULL')
                                FROM agent_run
                                WHERE id = %d
                                """
                                        .formatted(fixture.runId(), fixture.runId())))
                        .containsEntry("reason", "历史版本未记录取消原因")
                        .containsEntry("user", "NULL");
            }
        } finally {
            historicalPostgres.stop();
        }
    }

    /**
     * 验证反馈、样本、评测结果、质量任务和客服记录的关键数据库约束。
     */
    @Test
    void rejectsInvalidQualityAndCustomerServiceRecords() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            QualityFixture fixture = createQualityFixture(connection);

            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_message_feedback (
                        message_id, conversation_id, agent_id,
                        subject_key_hash, feedback_type,
                        handled_by_user_id
                    )
                    VALUES (%d, %d, %d, '%s', 'DISLIKE', %d)
                    """
                            .formatted(
                                    fixture.messageId(),
                                    fixture.conversationId(),
                                    fixture.agentId(),
                                    "a".repeat(64),
                                    fixture.auditUserId()),
                    "ck_agent_message_feedback_handler");
            long feedbackId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO agent_message_feedback (
                        message_id, conversation_id, agent_id,
                        subject_key_hash, feedback_type,
                        handled_by_user_id, handled_at
                    )
                    VALUES (
                        %d, %d, %d, '%s', 'DISLIKE', %d, CURRENT_TIMESTAMP
                    )
                    RETURNING id
                    """
                            .formatted(
                                    fixture.messageId(),
                                    fixture.conversationId(),
                                    fixture.agentId(),
                                    "b".repeat(64),
                                    fixture.auditUserId()));
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_message_feedback (
                        message_id, conversation_id, agent_id,
                        subject_key_hash, feedback_type
                    )
                    VALUES (%d, %d, %d, '%s', 'LIKE')
                    """
                            .formatted(
                                    fixture.messageId(),
                                    fixture.conversationId(),
                                    fixture.agentId(),
                                    "b".repeat(64)),
                    "uk_agent_message_feedback_subject");

            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_evaluation_sample (
                        dataset_id, question, knowledge_scope
                    )
                    VALUES (%d, '错误 JSON 样本', '[]'::JSONB)
                    """
                            .formatted(fixture.datasetId()),
                    "ck_agent_evaluation_sample_json");
            long sampleId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO agent_evaluation_sample (
                        dataset_id, question, source_feedback_id
                    )
                    VALUES (%d, '如何办理请假？', %d)
                    RETURNING id
                    """
                            .formatted(fixture.datasetId(), feedbackId));
            long evaluationRunId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO agent_evaluation_run (
                        dataset_id, dataset_version, agent_id, publication_id,
                        evaluation_type, total_count, created_by_user_id
                    )
                    VALUES (%d, 1, %d, %d, 'RULE', 1, %d)
                    RETURNING id
                    """
                            .formatted(
                                    fixture.datasetId(),
                                    fixture.agentId(),
                                    fixture.publicationId(),
                                    fixture.createdByUserId()));
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_evaluation_result (
                        evaluation_run_id, sample_id, sample_snapshot,
                        reviewed_by_user_id
                    )
                    VALUES (%d, %d, '{}'::JSONB, %d)
                    """
                            .formatted(
                                    evaluationRunId,
                                    sampleId,
                                    fixture.auditUserId()),
                    "ck_agent_evaluation_result_review");
            long resultId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO agent_evaluation_result (
                        evaluation_run_id, sample_id, sample_snapshot,
                        reviewed_by_user_id, reviewed_at
                    )
                    VALUES (
                        %d, %d, '{}'::JSONB, %d, CURRENT_TIMESTAMP
                    )
                    RETURNING id
                    """
                            .formatted(
                                    evaluationRunId,
                                    sampleId,
                                    fixture.auditUserId()));
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_evaluation_result (
                        evaluation_run_id, sample_id, sample_snapshot
                    )
                    VALUES (%d, %d, '{}'::JSONB)
                    """
                            .formatted(evaluationRunId, sampleId),
                    "uk_agent_evaluation_result_sample");
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_quality_task (
                        title, agent_id, source_type, status, created_by_user_id
                    )
                    VALUES (
                        '缺少验收记录的任务', %d, 'MANUAL', 'COMPLETED', %d
                    )
                    """
                            .formatted(fixture.agentId(), fixture.createdByUserId()),
                    "ck_agent_quality_task_completion");
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO conversation_service_record (
                        conversation_id, action_type, operator_user_id
                    )
                    VALUES (%d, 'CLAIMED', %d)
                    """
                            .formatted(
                                    fixture.conversationId(),
                                    fixture.createdByUserId()),
                    "ck_conversation_service_record_transition");

            assertThat(executeUpdate(
                            connection,
                            """
                            DELETE FROM sys_user
                            WHERE id = %d
                            """
                                    .formatted(fixture.auditUserId())))
                    .isOne();
            Map<String, String> retainedAuditFacts = queryPairs(
                    connection,
                    """
                    SELECT 'feedback',
                           COALESCE(handled_by_user_id::TEXT, 'NULL') || '|'
                               || (handled_at IS NOT NULL)::TEXT
                    FROM agent_message_feedback
                    WHERE id = %d
                    UNION ALL
                    SELECT 'evaluation_result',
                           COALESCE(reviewed_by_user_id::TEXT, 'NULL') || '|'
                               || (reviewed_at IS NOT NULL)::TEXT
                    FROM agent_evaluation_result
                    WHERE id = %d
                    """
                            .formatted(feedbackId, resultId));
            assertThat(retainedAuditFacts)
                    .containsEntry("feedback", "NULL|true")
                    .containsEntry("evaluation_result", "NULL|true");
            connection.rollback();
        }
    }

    /**
     * 验证 V15 外部服务、附件、运维、清理审批和归档恢复的关键约束。
     */
    @Test
    void rejectsInvalidOperationsStorageAndArchiveRecords() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            QualityFixture fixture = createQualityFixture(connection);

            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO sys_external_service_config (
                        name, service_type, provider_code, base_url,
                        config_json, created_by_user_id
                    )
                    VALUES (
                        '错误外部服务', 'MINERU', 'mineru-http',
                        'https://example.invalid', '[]'::JSONB, %d
                    )
                    """
                            .formatted(fixture.createdByUserId()),
                    "ck_sys_external_service_config_json");
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_message_attachment (
                        message_id, attachment_type, processing_status
                    )
                    VALUES (%d, 'AUDIO_OUTPUT', 'AVAILABLE')
                    """
                            .formatted(fixture.messageId()),
                    "ck_agent_message_attachment_available");
            assertStatementRejected(
                    connection,
                    """
                    UPDATE agent_run
                    SET cancel_requested_at = CURRENT_TIMESTAMP,
                        cancelled_by_user_id = %d
                    WHERE id = %d
                    """
                            .formatted(fixture.createdByUserId(), fixture.runId()),
                    "ck_agent_run_cancel_request");
            assertThat(executeUpdate(
                            connection,
                            """
                            UPDATE agent_run
                            SET cancel_requested_at = CURRENT_TIMESTAMP,
                                cancelled_by_user_id = %d,
                                cancel_reason = '管理员停止测试运行'
                            WHERE id = %d
                            """
                                    .formatted(
                                            fixture.createdByUserId(),
                                            fixture.runId())))
                    .isOne();
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO sys_operation_task (
                        task_type, progress_current, progress_total,
                        created_by_user_id
                    )
                    VALUES ('STORAGE_SCAN', 2, 1, %d)
                    """
                            .formatted(fixture.createdByUserId()),
                    "ck_sys_operation_task_progress");

            long operationTaskId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO sys_operation_task (
                        task_type, created_by_user_id
                    )
                    VALUES ('STORAGE_SCAN', %d)
                    RETURNING id
                    """
                            .formatted(fixture.createdByUserId()));
            long scanId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO sys_storage_scan (
                        operation_task_id, scan_type
                    )
                    VALUES (%d, 'CONSISTENCY')
                    RETURNING id
                    """
                            .formatted(operationTaskId));
            long issueId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO sys_storage_issue (
                        scan_id, issue_type, bucket, object_key
                    )
                    VALUES (%d, 'ORPHAN', 'test-bucket', 'orphan.wav')
                    RETURNING id
                    """
                            .formatted(scanId));
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO sys_storage_cleanup_request (
                        storage_issue_id, status, request_reason,
                        requested_by_user_id
                    )
                    VALUES (%d, 'APPROVED', '清理孤儿对象', %d)
                    """
                            .formatted(issueId, fixture.createdByUserId()),
                    "ck_sys_storage_cleanup_decision");

            long policyId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO sys_archive_policy (
                        name, resource_type, retention_days,
                        archive_bucket, archive_prefix, created_by_user_id
                    )
                    VALUES (
                        '运行归档策略', 'AGENT_RUN', 30,
                        'archive-bucket', 'runs/', %d
                    )
                    RETURNING id
                    """
                            .formatted(fixture.createdByUserId()));
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO sys_archive_batch (
                        policy_id, status, created_by_user_id
                    )
                    VALUES (%d, 'VERIFIED', %d)
                    """
                            .formatted(policyId, fixture.createdByUserId()),
                    "ck_sys_archive_batch_verified");
            long batchId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO sys_archive_batch (
                        policy_id, created_by_user_id
                    )
                    VALUES (%d, %d)
                    RETURNING id
                    """
                            .formatted(policyId, fixture.createdByUserId()));
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO sys_archive_item (
                        batch_id, resource_type, resource_id,
                        archive_object_key, payload_hash, restore_status
                    )
                    VALUES (
                        %d, 'AGENT_RUN', '1', 'runs/1.json', '%s', 'SUCCEEDED'
                    )
                    """
                            .formatted(batchId, "a".repeat(64)),
                    "ck_sys_archive_item_restore");
            connection.rollback();
        }
    }

    /**
     * 验证渠道、平台 Key、回调去重和人工消息的关键数据库约束。
     */
    @Test
    void rejectsInvalidChannelAndOpenPlatformRecords() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            AgentOrchestrationFixture fixture = createAgentOrchestrationFixture(connection);
            long publicationId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO agent_publication (
                        agent_id, version_no, draft_workflow_version,
                        schema_version, snapshot_json
                    )
                    VALUES (%d, 1, 1, 1, '{}'::JSONB)
                    RETURNING id
                    """
                            .formatted(fixture.agentId()));
            long userId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO sys_user (username, password_hash)
                    VALUES ('open-platform-admin', 'password-hash')
                    RETURNING id
                    """);
            long channelId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO agent_channel (
                        channel_key, name, channel_type, agent_id, status
                    )
                    VALUES (
                        'constraint-channel', '约束测试渠道', 'WEB', %d, 'ENABLED'
                    )
                    RETURNING id
                    """
                            .formatted(fixture.agentId()));

            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_channel (
                        channel_key, name, channel_type, agent_id,
                        publication_mode, publication_id
                    )
                    VALUES (
                        'invalid-current-channel', '错误当前版本渠道', 'WEB', %d,
                        'CURRENT', %d
                    )
                    """
                            .formatted(fixture.agentId(), publicationId),
                    "ck_agent_channel_publication");
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO sys_api_key (
                        name, key_prefix, key_digest, scopes, created_by_user_id
                    )
                    VALUES (
                        '错误 JSON Key', 'invalid-json', '%s',
                        '{}'::JSONB, %d
                    )
                    """
                            .formatted("c".repeat(64), userId),
                    "ck_sys_api_key_json");

            long apiKeyId = insertAndReturnId(
                    connection,
                    """
                    INSERT INTO sys_api_key (
                        name, key_prefix, key_digest, scopes, resource_scope,
                        created_by_user_id
                    )
                    VALUES (
                        '约束测试 Key', 'constraint-key', '%s',
                        '["AGENT_CHAT"]'::JSONB, '{"agentIds":[%d]}'::JSONB, %d
                    )
                    RETURNING id
                    """
                            .formatted("d".repeat(64), fixture.agentId(), userId));
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO sys_api_key (
                        name, key_prefix, key_digest, created_by_user_id
                    )
                    VALUES ('重复摘要 Key', 'duplicate-key', '%s', %d)
                    """
                            .formatted("d".repeat(64), userId),
                    "uk_sys_api_key_digest");

            executeUpdate(
                    connection,
                    """
                    INSERT INTO sys_open_api_access_log (
                        access_type, api_key_id, channel_id, agent_id,
                        request_id, trace_id, external_event_id,
                        http_method, path_template
                    )
                    VALUES (
                        'CALLBACK', %d, %d, %d,
                        'request-callback-1', 'trace-callback',
                        'external-event-1', 'POST', '/api/callback/v1/channels/{channelKey}'
                    )
                    """
                            .formatted(apiKeyId, channelId, fixture.agentId()));
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO sys_open_api_access_log (
                        access_type, channel_id, agent_id,
                        request_id, trace_id, external_event_id,
                        http_method, path_template
                    )
                    VALUES (
                        'CALLBACK', %d, %d,
                        'request-callback-2', 'trace-callback',
                        'external-event-1', 'POST', '/api/callback/v1/channels/{channelKey}'
                    )
                    """
                            .formatted(channelId, fixture.agentId()),
                    "uk_sys_open_api_access_external_event");
            assertStatementRejected(
                    connection,
                    """
                    UPDATE agent_conversation
                    SET service_status = 'HUMAN'
                    WHERE id = %d
                    """
                            .formatted(fixture.conversationId()),
                    "ck_agent_conversation_assignment");
            assertStatementRejected(
                    connection,
                    """
                    INSERT INTO agent_message (
                        conversation_id, role, content, sender_user_id
                    )
                    VALUES (%d, 'USER', '错误发送者', %d)
                    """
                            .formatted(fixture.conversationId(), userId),
                    "ck_agent_message_sender");
            connection.rollback();
        }
    }

    /**
     * 验证应用启动时已经按顺序执行系统和知识模块迁移。
     *
     * @param connection 数据库连接
     */
    private void assertFlywayHistory(Connection connection) throws SQLException {
        Set<String> versions = querySingleColumn(
                connection,
                """
                SELECT version
                FROM flyway_schema_history
                WHERE success = TRUE
                ORDER BY installed_rank
                """);
        assertThat(versions).containsExactly(
                "1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13",
                "14", "15");
    }

    /**
     * 验证数据库已经启用向量和文本相似度扩展。
     *
     * @param connection 数据库连接
     */
    private void assertDatabaseExtensions(Connection connection) throws SQLException {
        Set<String> extensions = querySingleColumn(
                connection,
                """
                SELECT extname
                FROM pg_extension
                WHERE extname IN ('vector', 'pg_trgm')
                """);

        assertThat(extensions).containsExactlyInAnyOrder("vector", "pg_trgm");
    }

    /**
     * 验证系统和知识业务表已经创建，且所有表和字段都有中文注释。
     *
     * @param connection 数据库连接
     */
    private void assertSystemTablesAndComments(Connection connection) throws SQLException {
        Set<String> tables = querySingleColumn(
                connection,
                """
                SELECT table_name
                FROM information_schema.tables
                WHERE table_schema = 'public'
                  AND table_type = 'BASE TABLE'
                  AND table_name <> 'flyway_schema_history'
                """);
        assertThat(tables)
                .containsExactlyInAnyOrderElementsOf(
                        union(SYSTEM_TABLES, KNOWLEDGE_TABLES, AGENT_TABLES));

        Map<String, String> tableComments = queryPairs(
                connection,
                """
                SELECT relation.relname, obj_description(relation.oid, 'pg_class')
                FROM pg_class relation
                JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                WHERE namespace.nspname = 'public'
                  AND relation.relkind = 'r'
                  AND relation.relname NOT LIKE 'flyway_%%'
                """);
        assertThat(tableComments.keySet())
                .containsExactlyInAnyOrderElementsOf(
                        union(SYSTEM_TABLES, KNOWLEDGE_TABLES, AGENT_TABLES));
        assertThat(tableComments.values()).allMatch(this::containsChinese);

        Map<String, String> columnComments = queryPairs(
                connection,
                """
                SELECT relation.relname || '.' || attribute.attname,
                       col_description(relation.oid, attribute.attnum)
                FROM pg_class relation
                JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                JOIN pg_attribute attribute ON attribute.attrelid = relation.oid
                WHERE namespace.nspname = 'public'
                  AND relation.relname NOT LIKE 'flyway_%%'
                  AND relation.relkind = 'r'
                  AND attribute.attnum > 0
                  AND NOT attribute.attisdropped
                """);
        assertThat(columnComments).isNotEmpty();
        assertThat(columnComments.values()).allMatch(this::containsChinese);
    }

    /**
     * 合并多组表名用于完整迁移断言。
     *
     * @param groups 表名分组
     * @return 合并后的不可变集合
     */
    @SafeVarargs
    private final Set<String> union(Set<String>... groups) {
        Set<String> values = new LinkedHashSet<>();
        for (Set<String> group : groups) {
            values.addAll(group);
        }
        return Set.copyOf(values);
    }

    /**
     * 验证供应商类型、模型能力、状态、唯一性和外键约束均由数据库明确声明。
     *
     * @param connection 数据库连接
     */
    private void assertDatabaseConstraints(Connection connection) throws SQLException {
        Map<String, String> checkConstraints = queryConstraintDefinitions(connection, "c");
        assertThat(checkConstraints.keySet())
                .containsExactlyInAnyOrder(
                        "ck_sys_user_status",
                        "ck_sys_ai_provider_type",
                        "ck_sys_ai_provider_status",
                        "ck_sys_model_config_capability",
                        "ck_sys_model_config_embedding_dimension",
                        "ck_sys_model_config_status",
                        "ck_sys_audit_log_result");
        assertThat(checkConstraints.get("ck_sys_ai_provider_type"))
                .contains("OPENAI_COMPATIBLE", "BAILIAN");
        assertThat(checkConstraints.get("ck_sys_model_config_capability"))
                .contains("CHAT", "EMBEDDING", "RERANK");
        assertThat(checkConstraints.get("ck_sys_user_status")).contains("ENABLED", "DISABLED");
        assertThat(checkConstraints.get("ck_sys_ai_provider_status")).contains("ENABLED", "DISABLED");
        assertThat(checkConstraints.get("ck_sys_model_config_status")).contains("ENABLED", "DISABLED");
        assertThat(checkConstraints.get("ck_sys_model_config_embedding_dimension"))
                .contains("EMBEDDING", "embedding_dimension");
        assertThat(checkConstraints.get("ck_sys_audit_log_result")).contains("SUCCESS", "FAILURE");

        Map<String, String> uniqueConstraints = queryConstraintDefinitions(connection, "u");
        assertThat(uniqueConstraints.keySet())
                .containsExactlyInAnyOrder(
                        "uk_sys_user_username",
                        "uk_sys_ai_provider_name",
                        "uk_sys_model_config_provider_capability_model");
        assertThat(uniqueConstraints.get("uk_sys_user_username")).contains("username");
        assertThat(uniqueConstraints.get("uk_sys_ai_provider_name")).contains("name");
        assertThat(uniqueConstraints.get("uk_sys_model_config_provider_capability_model"))
                .contains("provider_id", "capability", "model_name");

        Map<String, String> foreignKeys = queryConstraintDefinitions(connection, "f");
        assertThat(foreignKeys.keySet())
                .containsExactlyInAnyOrder(
                        "fk_sys_model_config_provider", "fk_sys_audit_log_operator_user");
        assertThat(foreignKeys.get("fk_sys_model_config_provider"))
                .contains("provider_id", "sys_ai_provider", "ON DELETE RESTRICT");
        assertThat(foreignKeys.get("fk_sys_audit_log_operator_user"))
                .contains("operator_user_id", "sys_user", "ON DELETE SET NULL");

        Map<String, String> allCheckConstraints = queryAllConstraintDefinitions(connection, "c");
        assertThat(allCheckConstraints)
                .containsKeys(
                        "ck_knowledge_document_status",
                        "ck_knowledge_job_attempt_count",
                        "ck_knowledge_index_version_dimension",
                        "ck_knowledge_index_version_status",
                        "ck_agent_definition_status",
                        "ck_agent_workflow_draft_schema_version",
                        "ck_agent_tool_connect_timeout",
                        "ck_agent_tool_read_timeout",
                        "ck_agent_tool_response_limit",
                        "ck_agent_tool_output_limit",
                        "ck_agent_tool_credential_pair",
                        "ck_agent_skill_validation",
                        "ck_agent_run_source",
                        "ck_agent_run_version",
                        "ck_agent_run_status",
                        "ck_agent_run_duration",
                        "ck_agent_run_failure",
                        "ck_agent_run_node_sequence",
                        "ck_agent_run_node_type",
                        "ck_agent_run_node_status",
                        "ck_agent_run_node_duration",
                        "ck_agent_run_node_failure",
                        "ck_agent_publication_version",
                        "ck_agent_publication_status",
                        "ck_agent_api_token_status",
                        "ck_agent_api_token_revocation",
                        "ck_agent_conversation_source",
                        "ck_agent_conversation_version",
                        "ck_agent_conversation_scope",
                        "ck_agent_message_role",
                        "ck_agent_message_content",
                        "ck_agent_definition_type",
                        "ck_agent_conversation_draft_version",
                        "ck_agent_conversation_draft_questions_array",
                        "ck_agent_conversation_draft_retrieval_mode",
                        "ck_agent_conversation_draft_relevance",
                        "ck_agent_conversation_draft_citation_budget",
                        "ck_knowledge_base_embedding_rebuild_status",
                        "ck_knowledge_base_embedding_rebuild_state",
                        "ck_knowledge_job_target_model",
                        "ck_knowledge_document_processing_mode",
                        "ck_knowledge_document_chunk_strategy",
                        "ck_knowledge_document_processing_parameters_object",
                        "ck_knowledge_document_qa_pair_count",
                        "ck_knowledge_chunk_page_number",
                        "ck_knowledge_qa_pair_index_version",
                        "ck_knowledge_qa_pair_position",
                        "ck_knowledge_qa_pair_content",
                        "ck_knowledge_chunk_index_type",
                        "ck_knowledge_chunk_index_qa_relation",
                        "ck_knowledge_import_batch_status",
                        "ck_knowledge_import_batch_mode",
                        "ck_knowledge_import_batch_strategy",
                        "ck_knowledge_import_batch_qa_model",
                        "ck_knowledge_import_batch_parameters_object",
                        "ck_knowledge_import_batch_generation",
                        "ck_knowledge_import_batch_target_version",
                        "ck_knowledge_import_file_storage_type",
                        "ck_knowledge_import_file_order",
                        "ck_knowledge_import_file_size",
                        "ck_knowledge_import_file_validation_status",
                        "ck_knowledge_import_file_preview_status",
                        "ck_knowledge_import_file_generation",
                        "ck_knowledge_import_file_counts",
                        "ck_knowledge_import_preview_generation",
                        "ck_knowledge_import_preview_item_type",
                        "ck_knowledge_import_preview_item_number",
                        "ck_knowledge_import_preview_source_chunk_number",
                        "ck_knowledge_import_preview_page_number",
                        "ck_knowledge_import_preview_token_count",
                        "ck_knowledge_import_preview_validation_status",
                        "ck_knowledge_import_preview_content",
                        "ck_knowledge_import_job_generation",
                        "ck_knowledge_import_job_type",
                        "ck_knowledge_import_job_status",
                        "ck_knowledge_import_job_stage",
                        "ck_knowledge_import_job_attempt_count",
                        "ck_knowledge_import_job_type_file");
        assertThat(allCheckConstraints.get("ck_knowledge_index_version_dimension"))
                .contains("vector_dimension = 1024");
        assertThat(allCheckConstraints.get("ck_agent_tool_response_limit"))
                .contains("1048576");
        assertThat(allCheckConstraints.get("ck_agent_tool_output_limit"))
                .contains("262144");
    }

    /**
     * 验证知识检索和 Agent 草稿所需索引按预期创建。
     *
     * @param connection 数据库连接
     */
    private void assertKnowledgeAndAgentIndexes(Connection connection) throws SQLException {
        Map<String, String> indexes = queryPairs(
                connection,
                """
                SELECT indexname, indexdef
                FROM pg_indexes
                WHERE schemaname = 'public'
                """);
        assertThat(indexes)
                .containsKeys(
                        "idx_knowledge_chunk_index_trgm",
                        "uk_knowledge_index_version_active",
                        "uk_knowledge_index_version_building",
                        "idx_vector_record_embedding_hnsw",
                        "idx_agent_workflow_draft_latest",
                        "idx_agent_run_agent_started",
                        "idx_agent_run_node_run_sequence",
                        "uk_agent_publication_current",
                        "uk_agent_publication_version",
                        "uk_agent_api_token_digest",
                        "idx_agent_message_conversation_created",
                        "idx_agent_definition_type_status",
                        "idx_agent_conversation_debug_owner",
                        "idx_agent_run_conversation_status",
                        "idx_knowledge_qa_pair_document_version",
                        "uk_knowledge_chunk_index_chunk_type",
                        "uk_knowledge_chunk_index_qa_type",
                        "idx_knowledge_chunk_index_qa_pair",
                        "uk_knowledge_import_batch_confirm_key",
                        "idx_knowledge_import_batch_owner_updated",
                        "idx_knowledge_import_batch_base_status",
                        "idx_knowledge_document_import_batch",
                        "idx_knowledge_import_file_batch_order",
                        "idx_knowledge_import_preview_page",
                        "uk_knowledge_import_job_preview",
                        "uk_knowledge_import_job_confirm",
                        "idx_knowledge_import_job_claim");
        assertThat(indexes.get("idx_knowledge_chunk_index_trgm"))
                .contains("USING gist", "gist_trgm_ops");
        assertThat(indexes.get("idx_vector_record_embedding_hnsw"))
                .contains("USING hnsw", "vector_cosine_ops");
        assertThat(indexes.get("uk_knowledge_index_version_active"))
                .contains("UNIQUE", "WHERE", "status", "'ACTIVE'");
        assertThat(indexes.get("uk_knowledge_index_version_building"))
                .contains("UNIQUE", "WHERE", "status", "'BUILDING'");
        assertThat(indexes.get("uk_agent_publication_current"))
                .contains("UNIQUE", "WHERE", "status", "'PUBLISHED'");
    }

    /**
     * 验证平台体验升级需要的字段、状态、外键和索引均已迁移。
     *
     * @param connection 数据库连接
     */
    private void assertPlatformExperienceMigration(Connection connection) throws SQLException {
        Map<String, String> columns = queryPairs(
                connection,
                """
                SELECT table_name || '.' || column_name,
                       data_type || '|' || is_nullable || '|' || COALESCE(column_default, '')
                FROM information_schema.columns
                WHERE table_schema = 'public'
                  AND (table_name, column_name) IN (
                      ('sys_user', 'display_name'),
                      ('agent_conversation', 'owner_user_id'),
                      ('agent_conversation', 'title'),
                      ('agent_message', 'run_id'),
                      ('agent_message', 'citations')
                  )
                """);
        assertThat(columns)
                .containsEntry("sys_user.display_name", "character varying|YES|")
                .containsEntry("agent_conversation.owner_user_id", "bigint|YES|")
                .containsEntry("agent_message.run_id", "bigint|YES|");
        assertThat(columns.get("agent_conversation.title"))
                .startsWith("character varying|NO|")
                .contains("新对话");
        assertThat(columns.get("agent_message.citations"))
                .startsWith("jsonb|NO|")
                .contains("'[]'::jsonb");

        Map<String, String> foreignKeys = queryAllConstraintDefinitions(connection, "f");
        assertThat(foreignKeys.get("fk_agent_conversation_owner_user"))
                .contains("owner_user_id", "sys_user", "ON DELETE RESTRICT");
        assertThat(foreignKeys.get("fk_agent_message_run"))
                .contains("run_id", "agent_run", "ON DELETE SET NULL");

        Map<String, String> checkConstraints = queryAllConstraintDefinitions(connection, "c");
        assertThat(checkConstraints.get("ck_knowledge_document_status"))
                .contains("DELETING", "DELETE_FAILED", "DELETED");
        assertThat(checkConstraints.get("ck_knowledge_job_type"))
                .contains("DELETE_DOCUMENT");
        assertThat(checkConstraints.get("ck_knowledge_job_stage"))
                .contains(
                        "job_type",
                        "PROCESS_DOCUMENT",
                        "REBUILD_INDEX",
                        "DELETE_DOCUMENT",
                        "PARSING",
                        "CLEANING_VECTOR",
                        "CLEANING_OBJECT",
                        "CLEANING_DATABASE",
                        "COMPLETED");
        assertThat(checkConstraints.get("ck_knowledge_job_target_model"))
                .contains("DELETE_DOCUMENT", "target_embedding_model_config_id IS NULL");
        assertThat(checkConstraints.get("ck_agent_message_citations_array"))
                .contains("jsonb_typeof", "citations", "'array'");

        Map<String, String> indexes = queryPairs(
                connection,
                """
                SELECT indexname, indexdef
                FROM pg_indexes
                WHERE schemaname = 'public'
                """);
        assertThat(indexes.get("idx_agent_conversation_owner_updated"))
                .contains("owner_user_id", "updated_at DESC", "id DESC");

        Map<String, String> objectComments = queryPairs(
                connection,
                """
                SELECT 'constraint.' || constraint_entry.conname,
                       obj_description(constraint_entry.oid, 'pg_constraint')
                FROM pg_constraint constraint_entry
                WHERE constraint_entry.conname IN (
                    'fk_agent_conversation_owner_user',
                    'fk_agent_message_run',
                    'ck_knowledge_document_status',
                    'ck_knowledge_job_type',
                    'ck_knowledge_job_stage',
                    'ck_knowledge_job_target_model',
                    'ck_agent_message_citations_array'
                )
                UNION ALL
                SELECT 'index.' || relation.relname,
                       obj_description(relation.oid, 'pg_class')
                FROM pg_class relation
                WHERE relation.relname = 'idx_agent_conversation_owner_updated'
                """);
        assertThat(objectComments).hasSize(8);
        assertThat(objectComments.values()).allMatch(this::containsChinese);
    }

    /**
     * 验证 V11 的 Agent 类型、对话草稿、知识处理快照和导入暂存结构已经迁移。
     *
     * @param connection 数据库连接
     */
    private void assertConversationAgentKnowledgeMigration(Connection connection)
            throws SQLException {
        Map<String, String> columns = queryPairs(
                connection,
                """
                SELECT table_name || '.' || column_name,
                       data_type || '|' || is_nullable || '|' || COALESCE(column_default, '')
                FROM information_schema.columns
                WHERE table_schema = 'public'
                  AND (table_name, column_name) IN (
                      ('agent_definition', 'agent_type'),
                      ('agent_conversation', 'conversation_scope'),
                      ('agent_run', 'conversation_id'),
                      ('agent_conversation_draft', 'version'),
                      ('knowledge_document', 'processing_mode'),
                      ('knowledge_document', 'chunk_strategy'),
                      ('knowledge_document', 'processing_parameters'),
                      ('knowledge_document', 'import_batch_id'),
                      ('knowledge_document', 'qa_pair_count'),
                      ('knowledge_chunk', 'page_number'),
                      ('knowledge_chunk_index', 'qa_pair_id'),
                      ('knowledge_import_batch', 'preview_generation'),
                      ('knowledge_import_file', 'content_hash'),
                      ('knowledge_import_preview_item', 'source_chunk_number'),
                      ('knowledge_import_job', 'attempt_count')
                  )
                """);
        assertThat(columns).containsKeys(
                "agent_definition.agent_type",
                "agent_conversation.conversation_scope",
                "agent_run.conversation_id",
                "agent_conversation_draft.version",
                "knowledge_document.processing_mode",
                "knowledge_document.chunk_strategy",
                "knowledge_document.processing_parameters",
                "knowledge_document.import_batch_id",
                "knowledge_document.qa_pair_count",
                "knowledge_chunk.page_number",
                "knowledge_chunk_index.qa_pair_id",
                "knowledge_import_batch.preview_generation",
                "knowledge_import_file.content_hash",
                "knowledge_import_preview_item.source_chunk_number",
                "knowledge_import_job.attempt_count");
        assertThat(columns.get("agent_definition.agent_type"))
                .startsWith("character varying|NO|")
                .contains("WORKFLOW");
        assertThat(columns.get("knowledge_document.processing_parameters"))
                .startsWith("jsonb|NO|")
                .contains("'{}'::jsonb");
        assertThat(columns.get("knowledge_document.qa_pair_count"))
                .startsWith("integer|NO|")
                .contains("0");

        Map<String, String> foreignKeys = queryAllConstraintDefinitions(connection, "f");
        assertThat(foreignKeys)
                .containsKeys(
                        "fk_agent_run_conversation",
                        "fk_knowledge_document_import_batch",
                        "fk_knowledge_qa_pair_document",
                        "fk_knowledge_qa_pair_source_chunk",
                        "fk_knowledge_qa_pair_model",
                        "fk_knowledge_chunk_index_qa_pair",
                        "fk_knowledge_import_batch_base",
                        "fk_knowledge_import_batch_user",
                        "fk_knowledge_import_batch_qa_model",
                        "fk_knowledge_import_file_batch",
                        "fk_knowledge_import_file_document",
                        "fk_knowledge_import_preview_batch",
                        "fk_knowledge_import_preview_file",
                        "fk_knowledge_import_job_batch",
                        "fk_knowledge_import_job_file");
        assertThat(foreignKeys.get("fk_agent_run_conversation"))
                .contains("conversation_id", "agent_conversation", "ON DELETE SET NULL");
        assertThat(foreignKeys.get("fk_knowledge_document_import_batch"))
                .contains("import_batch_id", "knowledge_import_batch", "ON DELETE SET NULL");

        Map<String, String> checks = queryAllConstraintDefinitions(connection, "c");
        assertThat(checks.get("ck_agent_conversation_scope"))
                .contains("DEBUG", "PORTAL", "PUBLIC", "OPEN_API");
        assertThat(checks.get("ck_knowledge_chunk_index_qa_relation"))
                .contains("QUESTION", "ANSWER", "qa_pair_id");
        assertThat(checks.get("ck_knowledge_import_job_type_file"))
                .contains("PREVIEW", "CONFIRM_BUILD", "file_id");
    }

    /**
     * 验证 V12 智能体运营字段、约束、外键和索引已经迁移。
     *
     * @param connection 数据库连接
     */
    private void assertAgentOrchestrationMigration(Connection connection) throws SQLException {
        Map<String, String> columns = queryPairs(
                connection,
                """
                SELECT table_name || '.' || column_name,
                       data_type || '|' || is_nullable || '|' || COALESCE(column_default, '')
                FROM information_schema.columns
                WHERE table_schema = 'public'
                  AND (table_name, column_name) IN (
                      ('agent_definition', 'enabled'),
                      ('agent_definition', 'avatar_storage_type'),
                      ('agent_conversation_draft', 'temperature'),
                      ('agent_conversation_draft', 'context_message_count'),
                      ('agent_conversation_draft', 'top_k'),
                      ('agent_conversation_draft', 'sort_strategy'),
                      ('agent_conversation_draft', 'intent_routing_enabled'),
                      ('agent_conversation_draft', 'fallback_policy'),
                      ('agent_draft_knowledge_base', 'weight'),
                      ('agent_draft_knowledge_base', 'filter_expression'),
                      ('agent_tool', 'builtin_code'),
                      ('agent_tool', 'business_api_code'),
                      ('agent_tool', 'config_json'),
                      ('agent_draft_tool', 'confirmation_policy'),
                      ('agent_run', 'trace_id'),
                      ('agent_run', 'model_call_count'),
                      ('agent_run', 'fallback_applied')
                  )
                """);
        assertThat(columns).containsKeys(
                "agent_definition.enabled",
                "agent_definition.avatar_storage_type",
                "agent_conversation_draft.temperature",
                "agent_conversation_draft.context_message_count",
                "agent_conversation_draft.top_k",
                "agent_conversation_draft.sort_strategy",
                "agent_conversation_draft.intent_routing_enabled",
                "agent_conversation_draft.fallback_policy",
                "agent_draft_knowledge_base.weight",
                "agent_draft_knowledge_base.filter_expression",
                "agent_tool.builtin_code",
                "agent_tool.business_api_code",
                "agent_tool.config_json",
                "agent_draft_tool.confirmation_policy",
                "agent_run.trace_id",
                "agent_run.model_call_count",
                "agent_run.fallback_applied");
        assertThat(columns.get("agent_definition.enabled"))
                .startsWith("boolean|NO|")
                .contains("true");
        assertThat(columns.get("agent_conversation_draft.temperature"))
                .startsWith("numeric|NO|")
                .contains("0.300");
        assertThat(columns.get("agent_draft_knowledge_base.filter_expression"))
                .startsWith("jsonb|NO|")
                .contains("'{}'::jsonb");
        assertThat(columns.get("agent_run.model_call_count"))
                .startsWith("integer|NO|")
                .contains("0");

        Map<String, String> foreignKeys = queryAllConstraintDefinitions(connection, "f");
        assertThat(foreignKeys)
                .containsKeys(
                        "fk_agent_conversation_draft_intent_model",
                        "fk_agent_intent_route_agent",
                        "fk_agent_tool_call_run",
                        "fk_agent_tool_call_node",
                        "fk_agent_tool_call_conversation",
                        "fk_agent_tool_call_tool",
                        "fk_agent_tool_call_confirmed_user",
                        "fk_agent_run_knowledge_run",
                        "fk_agent_run_knowledge_node",
                        "fk_agent_run_knowledge_base",
                        "fk_agent_run_cancelled_user");

        Map<String, String> checks = queryAllConstraintDefinitions(connection, "c");
        assertThat(checks)
                .containsKeys(
                        "ck_agent_definition_avatar",
                        "ck_agent_conversation_draft_temperature",
                        "ck_agent_conversation_draft_context_count",
                        "ck_agent_conversation_draft_top_k",
                        "ck_agent_conversation_draft_sort",
                        "ck_agent_conversation_draft_fallback",
                        "ck_agent_draft_knowledge_weight",
                        "ck_agent_draft_knowledge_filter",
                        "ck_agent_intent_route_mode",
                        "ck_agent_intent_route_target",
                        "ck_agent_intent_route_recognition_config",
                        "ck_agent_intent_route_target_config",
                        "ck_agent_tool_type_config",
                        "ck_agent_tool_config_json",
                        "ck_agent_tool_risk_level",
                        "ck_agent_tool_confirmation_policy",
                        "ck_agent_draft_tool_confirmation_policy",
                        "ck_agent_tool_call_status",
                        "ck_agent_tool_call_confirmation_status",
                        "ck_agent_tool_call_security_status",
                        "ck_agent_run_knowledge_counts",
                        "ck_agent_run_model_call_count",
                        "ck_agent_run_cancel_request",
                        "ck_agent_run_node_type",
                        "ck_agent_publication_version");
        assertThat(checks.get("ck_agent_intent_route_target"))
                .contains(
                        "KNOWLEDGE_QA",
                        "SMALL_TALK",
                        "BUSINESS_CONSULT",
                        "HUMAN_SERVICE",
                        "REFUSAL",
                        "SAFETY_SENSITIVE",
                        "PROCESS_HANDLING");
        assertThat(checks.get("ck_agent_publication_version"))
                .contains("schema_version", "1", "2");
        assertThat(checks.get("ck_agent_run_node_type"))
                .contains("INTENT", "TOOL", "TOOL_CONFIRMATION", "HANDOFF");

        Map<String, String> indexes = queryPairs(
                connection,
                """
                SELECT indexname, indexdef
                FROM pg_indexes
                WHERE schemaname = 'public'
                """);
        assertThat(indexes)
                .containsKeys(
                        "idx_agent_definition_management",
                        "idx_agent_definition_name_trgm",
                        "idx_agent_draft_knowledge_active",
                        "uk_agent_intent_route_default",
                        "idx_agent_intent_route_active",
                        "uk_agent_tool_builtin_code",
                        "uk_agent_tool_business_api_code",
                        "idx_agent_draft_tool_order",
                        "uk_agent_tool_call_confirmation_digest",
                        "idx_agent_tool_call_tool_time",
                        "idx_agent_tool_call_audit",
                        "idx_agent_run_knowledge_base",
                        "idx_agent_run_trace",
                        "idx_agent_run_status_started");
        assertThat(indexes.get("uk_agent_intent_route_default"))
                .contains("UNIQUE", "WHERE", "default_route", "enabled");
        assertThat(indexes.get("idx_agent_definition_name_trgm"))
                .contains("USING gist", "gist_trgm_ops");
    }

    /**
     * 验证 V13 渠道和开放平台字段、约束、外键及索引已经迁移。
     *
     * @param connection 数据库连接
     */
    private void assertChannelsAndOpenPlatformMigration(Connection connection)
            throws SQLException {
        Map<String, String> columns = queryPairs(
                connection,
                """
                SELECT table_name || '.' || column_name,
                       data_type || '|' || is_nullable || '|' || COALESCE(column_default, '')
                FROM information_schema.columns
                WHERE table_schema = 'public'
                  AND (table_name, column_name) IN (
                      ('agent_channel', 'channel_key'),
                      ('agent_channel', 'channel_type'),
                      ('agent_channel', 'access_policy'),
                      ('agent_channel', 'ip_allowlist'),
                      ('agent_channel', 'config_json'),
                      ('agent_conversation', 'channel_id'),
                      ('agent_conversation', 'subject_type'),
                      ('agent_conversation', 'service_status'),
                      ('agent_message', 'sender_user_id'),
                      ('agent_run', 'channel_id'),
                      ('agent_run', 'api_key_id'),
                      ('sys_api_key', 'key_digest'),
                      ('sys_api_key', 'scopes'),
                      ('sys_api_key', 'resource_scope'),
                      ('sys_api_usage_window', 'request_count'),
                      ('sys_api_idempotency_record', 'status'),
                      ('sys_open_api_access_log', 'external_event_id'),
                      ('sys_webhook_subscription', 'event_types'),
                      ('sys_webhook_delivery', 'attempt_count'),
                      ('agent_channel_reply_delivery', 'run_id'),
                      ('agent_channel_reply_delivery', 'message_id'),
                      ('agent_channel_reply_delivery', 'encrypted_delivery_context'),
                      ('agent_channel_reply_delivery', 'status'),
                      ('agent_channel_reply_delivery', 'attempt_count'),
                      ('agent_channel_reply_delivery', 'lease_until')
                  )
                """);
        assertThat(columns).containsKeys(
                "agent_channel.channel_key",
                "agent_channel.channel_type",
                "agent_channel.access_policy",
                "agent_channel.ip_allowlist",
                "agent_channel.config_json",
                "agent_conversation.channel_id",
                "agent_conversation.subject_type",
                "agent_conversation.service_status",
                "agent_message.sender_user_id",
                "agent_run.channel_id",
                "agent_run.api_key_id",
                "sys_api_key.key_digest",
                "sys_api_key.scopes",
                "sys_api_key.resource_scope",
                "sys_api_usage_window.request_count",
                "sys_api_idempotency_record.status",
                "sys_open_api_access_log.external_event_id",
                "sys_webhook_subscription.event_types",
                "sys_webhook_delivery.attempt_count",
                "agent_channel_reply_delivery.run_id",
                "agent_channel_reply_delivery.message_id",
                "agent_channel_reply_delivery.encrypted_delivery_context",
                "agent_channel_reply_delivery.status",
                "agent_channel_reply_delivery.attempt_count",
                "agent_channel_reply_delivery.lease_until");
        assertThat(columns.get("agent_channel.access_policy"))
                .startsWith("character varying|NO|")
                .contains("ANONYMOUS");
        assertThat(columns.get("agent_conversation.subject_type"))
                .startsWith("character varying|NO|")
                .contains("ANONYMOUS");
        assertThat(columns.get("sys_api_key.scopes"))
                .startsWith("jsonb|NO|")
                .contains("'[]'::jsonb");
        assertThat(columns.get("sys_api_usage_window.request_count"))
                .startsWith("integer|NO|")
                .contains("0");

        Map<String, String> foreignKeys = queryAllConstraintDefinitions(connection, "f");
        assertThat(foreignKeys).containsKeys(
                "fk_agent_channel_agent",
                "fk_agent_channel_publication",
                "fk_agent_channel_knowledge_channel",
                "fk_agent_channel_knowledge_base",
                "fk_agent_conversation_channel",
                "fk_agent_conversation_assigned_user",
                "fk_agent_message_sender_user",
                "fk_sys_api_key_legacy_token",
                "fk_sys_api_key_created_user",
                "fk_sys_api_usage_key",
                "fk_sys_api_idempotency_key",
                "fk_sys_open_api_access_key",
                "fk_sys_open_api_access_channel",
                "fk_sys_webhook_subscription_key",
                "fk_sys_webhook_delivery_subscription",
                "fk_agent_channel_reply_delivery_channel",
                "fk_agent_channel_reply_delivery_conversation",
                "fk_agent_channel_reply_delivery_run",
                "fk_agent_channel_reply_delivery_message",
                "fk_agent_run_channel",
                "fk_agent_run_api_key");
        assertThat(foreignKeys.get("fk_sys_api_key_legacy_token"))
                .contains("legacy_agent_token_id", "agent_api_token", "ON DELETE RESTRICT");
        assertThat(foreignKeys.get("fk_agent_run_channel"))
                .contains("channel_id", "agent_channel", "ON DELETE SET NULL");

        Map<String, String> checks = queryAllConstraintDefinitions(connection, "c");
        assertThat(checks).containsKeys(
                "ck_agent_channel_type",
                "ck_agent_channel_publication",
                "ck_agent_channel_status",
                "ck_agent_channel_access_policy",
                "ck_agent_channel_limits",
                "ck_agent_channel_json",
                "ck_agent_channel_self_check",
                "ck_agent_conversation_scope",
                "ck_agent_conversation_subject_type",
                "ck_agent_conversation_service_status",
                "ck_agent_conversation_assignment",
                "ck_agent_message_role",
                "ck_agent_message_sender",
                "ck_sys_api_key_json",
                "ck_sys_api_key_limits",
                "ck_sys_api_key_status",
                "ck_sys_api_key_revocation",
                "ck_sys_api_key_owner",
                "ck_sys_api_usage_window_type",
                "ck_sys_api_usage_window_count",
                "ck_sys_api_idempotency_status",
                "ck_sys_api_idempotency_response",
                "ck_sys_open_api_access_type",
                "ck_sys_open_api_access_risk",
                "ck_sys_open_api_access_duration",
                "ck_sys_webhook_subscription_json",
                "ck_sys_webhook_subscription_status",
                "ck_sys_webhook_delivery_payload",
                "ck_sys_webhook_delivery_status",
                "ck_sys_webhook_delivery_attempt",
                "ck_agent_channel_reply_delivery_status",
                "ck_agent_channel_reply_delivery_attempt",
                "ck_agent_channel_reply_delivery_message",
                "ck_agent_channel_reply_delivery_lease",
                "ck_agent_channel_reply_delivery_success");
        assertThat(checks.get("ck_agent_channel_type"))
                .contains(
                        "WEB",
                        "H5",
                        "EMBED",
                        "OPEN_API",
                        "WE_COM",
                        "DINGTALK",
                        "WECHAT_OFFICIAL",
                        "WECHAT_MINI_PROGRAM");
        assertThat(checks.get("ck_agent_channel_access_policy"))
                .contains("ANONYMOUS", "LIGHT_IDENTITY", "API_KEY", "SIGNED_CALLBACK");
        assertThat(checks.get("ck_agent_conversation_scope"))
                .contains("DEBUG", "PORTAL", "PUBLIC", "OPEN_API", "CHANNEL");
        assertThat(checks.get("ck_agent_message_role"))
                .contains("USER", "ASSISTANT", "HUMAN");

        Map<String, String> indexes = queryPairs(
                connection,
                """
                SELECT indexname, indexdef
                FROM pg_indexes
                WHERE schemaname = 'public'
                """);
        assertThat(indexes).containsKeys(
                "uk_agent_channel_key",
                "idx_agent_channel_management",
                "uk_agent_conversation_external",
                "idx_agent_conversation_service",
                "uk_sys_api_key_digest",
                "uk_sys_api_key_legacy",
                "idx_sys_api_key_status_expiry",
                "idx_sys_api_key_prefix",
                "uk_sys_api_idempotency",
                "idx_sys_api_idempotency_expiry",
                "uk_sys_open_api_access_request",
                "uk_sys_open_api_access_external_event",
                "idx_sys_open_api_access_key",
                "idx_sys_open_api_access_channel",
                "idx_sys_open_api_access_trace",
                "idx_sys_open_api_access_path_status",
                "uk_sys_webhook_subscription_name",
                "uk_sys_webhook_delivery_event",
                "idx_sys_webhook_delivery_claim",
                "uk_agent_channel_reply_delivery_run",
                "idx_agent_channel_reply_delivery_claim",
                "idx_agent_run_channel_started",
                "idx_agent_run_api_key_started");
        assertThat(indexes.get("uk_agent_conversation_external"))
                .contains("UNIQUE", "WHERE", "external_conversation_id");
        assertThat(indexes.get("uk_sys_api_key_legacy"))
                .contains("UNIQUE", "WHERE", "legacy_agent_token_id");
        assertThat(indexes.get("uk_sys_open_api_access_external_event"))
                .contains("UNIQUE", "WHERE", "external_event_id");
    }

    /**
     * 验证 V14 质量、评测和客服表的字段、约束、外键及索引已经迁移。
     *
     * @param connection 数据库连接
     */
    private void assertQualityAndCustomerServiceMigration(Connection connection)
            throws SQLException {
        Map<String, String> columns = queryPairs(
                connection,
                """
                SELECT table_name || '.' || column_name,
                       data_type || '|' || is_nullable || '|' || COALESCE(column_default, '')
                FROM information_schema.columns
                WHERE table_schema = 'public'
                  AND (table_name, column_name) IN (
                      ('agent_message_feedback', 'feedback_type'),
                      ('agent_message_feedback', 'handling_status'),
                      ('agent_message_feedback', 'optimization_status'),
                      ('agent_message_feedback', 'handled_at'),
                      ('agent_evaluation_dataset', 'current_version'),
                      ('agent_evaluation_sample', 'knowledge_scope'),
                      ('agent_evaluation_sample', 'tags'),
                      ('agent_evaluation_run', 'evaluation_config'),
                      ('agent_evaluation_run', 'status'),
                      ('agent_evaluation_result', 'sample_snapshot'),
                      ('agent_evaluation_result', 'evaluation_evidence'),
                      ('agent_quality_task', 'source_type'),
                      ('agent_quality_task', 'status'),
                      ('conversation_service_record', 'action_type'),
                      ('conversation_service_record', 'metadata')
                  )
                """);
        assertThat(columns).containsKeys(
                "agent_message_feedback.feedback_type",
                "agent_message_feedback.handling_status",
                "agent_message_feedback.optimization_status",
                "agent_message_feedback.handled_at",
                "agent_evaluation_dataset.current_version",
                "agent_evaluation_sample.knowledge_scope",
                "agent_evaluation_sample.tags",
                "agent_evaluation_run.evaluation_config",
                "agent_evaluation_run.status",
                "agent_evaluation_result.sample_snapshot",
                "agent_evaluation_result.evaluation_evidence",
                "agent_quality_task.source_type",
                "agent_quality_task.status",
                "conversation_service_record.action_type",
                "conversation_service_record.metadata");
        assertThat(columns.get("agent_message_feedback.handling_status"))
                .startsWith("character varying|NO|")
                .contains("PENDING");
        assertThat(columns.get("agent_evaluation_dataset.current_version"))
                .startsWith("bigint|NO|")
                .contains("1");
        assertThat(columns.get("agent_evaluation_sample.knowledge_scope"))
                .startsWith("jsonb|NO|")
                .contains("'{}'::jsonb");
        assertThat(columns.get("agent_evaluation_result.evaluation_evidence"))
                .startsWith("jsonb|NO|")
                .contains("'{}'::jsonb");

        Map<String, String> foreignKeys = queryAllConstraintDefinitions(connection, "f");
        assertThat(foreignKeys).containsKeys(
                "fk_agent_message_feedback_message",
                "fk_agent_message_feedback_conversation",
                "fk_agent_message_feedback_agent",
                "fk_agent_message_feedback_channel",
                "fk_agent_message_feedback_handler",
                "fk_agent_evaluation_dataset_creator",
                "fk_agent_evaluation_sample_dataset",
                "fk_agent_evaluation_sample_feedback",
                "fk_agent_evaluation_run_dataset",
                "fk_agent_evaluation_run_agent",
                "fk_agent_evaluation_run_publication",
                "fk_agent_evaluation_run_model",
                "fk_agent_evaluation_run_cancelled_user",
                "fk_agent_evaluation_run_creator",
                "fk_agent_evaluation_result_run",
                "fk_agent_evaluation_result_sample",
                "fk_agent_evaluation_result_agent_run",
                "fk_agent_evaluation_result_reviewer",
                "fk_agent_quality_task_agent",
                "fk_agent_quality_task_knowledge",
                "fk_agent_quality_task_retest_result",
                "fk_agent_quality_task_assignee",
                "fk_agent_quality_task_creator",
                "fk_conversation_service_record_conversation",
                "fk_conversation_service_record_operator");
        assertThat(foreignKeys.get("fk_agent_message_feedback_handler"))
                .contains("handled_by_user_id", "sys_user", "ON DELETE SET NULL");
        assertThat(foreignKeys.get("fk_agent_evaluation_result_reviewer"))
                .contains("reviewed_by_user_id", "sys_user", "ON DELETE SET NULL");

        Map<String, String> checks = queryAllConstraintDefinitions(connection, "c");
        assertThat(checks).containsKeys(
                "ck_agent_message_feedback_type",
                "ck_agent_message_feedback_handling",
                "ck_agent_message_feedback_optimization",
                "ck_agent_message_feedback_handler",
                "ck_agent_evaluation_dataset_version",
                "ck_agent_evaluation_dataset_status",
                "ck_agent_evaluation_sample_question",
                "ck_agent_evaluation_sample_json",
                "ck_agent_evaluation_run_type",
                "ck_agent_evaluation_run_model",
                "ck_agent_evaluation_run_config",
                "ck_agent_evaluation_run_status",
                "ck_agent_evaluation_run_counts",
                "ck_agent_evaluation_run_attempt",
                "ck_agent_evaluation_result_status",
                "ck_agent_evaluation_result_json",
                "ck_agent_evaluation_result_review",
                "ck_agent_quality_task_title",
                "ck_agent_quality_task_source",
                "ck_agent_quality_task_priority",
                "ck_agent_quality_task_status",
                "ck_agent_quality_task_completion",
                "ck_conversation_service_record_action",
                "ck_conversation_service_record_metadata",
                "ck_conversation_service_record_status",
                "ck_conversation_service_record_transition");
        assertThat(checks.get("ck_agent_message_feedback_handler"))
                .contains("handled_by_user_id IS NULL", "handled_at IS NOT NULL");
        assertThat(checks.get("ck_agent_evaluation_result_review"))
                .contains("reviewed_by_user_id IS NULL", "reviewed_at IS NOT NULL");

        Map<String, String> indexes = queryPairs(
                connection,
                """
                SELECT indexname, indexdef
                FROM pg_indexes
                WHERE schemaname = 'public'
                """);
        assertThat(indexes).containsKeys(
                "uk_agent_message_feedback_subject",
                "idx_agent_message_feedback_management",
                "idx_agent_message_feedback_agent",
                "idx_agent_message_feedback_channel",
                "idx_agent_evaluation_dataset_status",
                "idx_agent_evaluation_sample_dataset",
                "idx_agent_evaluation_run_claim",
                "idx_agent_evaluation_run_management",
                "uk_agent_evaluation_result_sample",
                "idx_agent_evaluation_result_status",
                "idx_agent_evaluation_result_run",
                "idx_agent_quality_task_management",
                "idx_agent_quality_task_agent",
                "idx_agent_quality_task_source",
                "idx_conversation_service_record_conversation");
        assertThat(indexes.get("idx_agent_evaluation_result_run"))
                .contains("WHERE", "agent_run_id IS NOT NULL");
    }

    /**
     * 验证 V15 外部服务、附件、任务取消、存储治理和归档结构已经迁移。
     *
     * @param connection 数据库连接
     */
    private void assertOperationsStorageArchiveMigration(Connection connection)
            throws SQLException {
        Map<String, String> columns = queryPairs(
                connection,
                """
                SELECT table_name || '.' || column_name,
                       data_type || '|' || is_nullable || '|' || COALESCE(column_default, '')
                FROM information_schema.columns
                WHERE table_schema = 'public'
                  AND (table_name, column_name) IN (
                      ('sys_external_service_config', 'service_type'),
                      ('sys_external_service_config', 'config_json'),
                      ('agent_message_attachment', 'attachment_type'),
                      ('agent_message_attachment', 'processing_status'),
                      ('knowledge_import_batch', 'parser_type'),
                      ('knowledge_import_batch', 'parser_config_snapshot'),
                      ('knowledge_document', 'parser_type'),
                      ('knowledge_document', 'parser_fallback_applied'),
                      ('knowledge_job', 'cancel_requested_at'),
                      ('knowledge_job', 'cancelled_by_user_id'),
                      ('knowledge_import_job', 'cancel_requested_at'),
                      ('knowledge_import_job', 'cancelled_by_user_id'),
                      ('sys_operation_task', 'task_type'),
                      ('sys_operation_task', 'request_json'),
                      ('sys_storage_scan', 'manifest_hash'),
                      ('sys_storage_issue', 'issue_type'),
                      ('sys_storage_cleanup_request', 'retention_until'),
                      ('sys_archive_policy', 'selection_config'),
                      ('sys_archive_batch', 'manifest_hash'),
                      ('sys_archive_item', 'restore_status')
                  )
                """);
        assertThat(columns).containsKeys(
                "sys_external_service_config.service_type",
                "sys_external_service_config.config_json",
                "agent_message_attachment.attachment_type",
                "agent_message_attachment.processing_status",
                "knowledge_import_batch.parser_type",
                "knowledge_import_batch.parser_config_snapshot",
                "knowledge_document.parser_type",
                "knowledge_document.parser_fallback_applied",
                "knowledge_job.cancel_requested_at",
                "knowledge_job.cancelled_by_user_id",
                "knowledge_import_job.cancel_requested_at",
                "knowledge_import_job.cancelled_by_user_id",
                "sys_operation_task.task_type",
                "sys_operation_task.request_json",
                "sys_storage_scan.manifest_hash",
                "sys_storage_issue.issue_type",
                "sys_storage_cleanup_request.retention_until",
                "sys_archive_policy.selection_config",
                "sys_archive_batch.manifest_hash",
                "sys_archive_item.restore_status");
        assertThat(columns.get("knowledge_import_batch.parser_type"))
                .startsWith("character varying|NO|")
                .contains("LOCAL");
        assertThat(columns.get("knowledge_document.parser_fallback_applied"))
                .startsWith("boolean|NO|")
                .contains("false");
        assertThat(columns.get("sys_operation_task.request_json"))
                .startsWith("jsonb|NO|")
                .contains("'{}'::jsonb");

        Map<String, String> foreignKeys = queryAllConstraintDefinitions(connection, "f");
        assertThat(foreignKeys).containsKeys(
                "fk_sys_external_service_config_creator",
                "fk_agent_message_attachment_message",
                "fk_agent_message_attachment_service",
                "fk_knowledge_import_batch_parser_service",
                "fk_knowledge_document_parser_service",
                "fk_knowledge_job_cancelled_user",
                "fk_knowledge_import_job_cancelled_user",
                "fk_sys_operation_task_creator",
                "fk_sys_operation_task_cancelled_user",
                "fk_sys_storage_scan_task",
                "fk_sys_storage_issue_scan",
                "fk_sys_storage_cleanup_issue",
                "fk_sys_archive_batch_policy",
                "fk_sys_archive_item_batch");
        assertThat(foreignKeys.get("fk_agent_message_attachment_message"))
                .contains("message_id", "agent_message", "ON DELETE CASCADE");
        assertThat(foreignKeys.get("fk_agent_message_attachment_service"))
                .contains(
                        "external_service_config_id",
                        "sys_external_service_config",
                        "ON DELETE SET NULL");
        assertThat(foreignKeys.get("fk_knowledge_job_cancelled_user"))
                .contains("cancelled_by_user_id", "sys_user", "ON DELETE SET NULL");

        Map<String, String> checks = queryAllConstraintDefinitions(connection, "c");
        assertThat(checks).containsKeys(
                "ck_sys_external_service_config_type",
                "ck_sys_external_service_config_json",
                "ck_agent_message_attachment_type",
                "ck_agent_message_attachment_object",
                "ck_agent_message_attachment_available",
                "ck_knowledge_import_batch_parser",
                "ck_knowledge_document_parser",
                "ck_knowledge_job_status",
                "ck_knowledge_job_cancel",
                "ck_knowledge_import_job_status",
                "ck_knowledge_import_job_cancel",
                "ck_sys_operation_task_type",
                "ck_sys_operation_task_json",
                "ck_sys_operation_task_progress",
                "ck_sys_storage_scan_manifest",
                "ck_sys_storage_issue_resource",
                "ck_sys_storage_cleanup_decision",
                "ck_sys_archive_policy_mode",
                "ck_sys_archive_batch_verified",
                "ck_sys_archive_item_restore");
        assertThat(checks.get("ck_knowledge_job_status")).contains("CANCELLED");
        assertThat(checks.get("ck_knowledge_import_job_status")).contains("CANCELLED");
        assertThat(checks.get("ck_sys_operation_task_type"))
                .contains(
                        "STORAGE_SCAN",
                        "STORAGE_CLEANUP",
                        "ARCHIVE_EXPORT",
                        "ARCHIVE_PURGE",
                        "ARCHIVE_RESTORE",
                        "EXTERNAL_SERVICE_TEST");

        Map<String, String> indexes = queryPairs(
                connection,
                """
                SELECT indexname, indexdef
                FROM pg_indexes
                WHERE schemaname = 'public'
                """);
        assertThat(indexes).containsKeys(
                "uk_sys_external_service_type_name",
                "idx_sys_external_service_type",
                "uk_agent_message_attachment_order",
                "uk_agent_message_attachment_object",
                "idx_agent_message_attachment_status",
                "idx_knowledge_import_batch_parser",
                "idx_knowledge_document_parser",
                "idx_knowledge_job_cancel",
                "idx_knowledge_import_job_cancel",
                "idx_sys_operation_task_claim",
                "idx_sys_operation_task_management",
                "uk_sys_storage_scan_task",
                "idx_sys_storage_scan_created",
                "uk_sys_storage_issue_identity",
                "idx_sys_storage_issue_management",
                "idx_sys_storage_issue_object",
                "uk_sys_storage_cleanup_active",
                "idx_sys_storage_cleanup_due",
                "uk_sys_archive_policy_name",
                "idx_sys_archive_policy_enabled",
                "uk_sys_archive_batch_operation_task",
                "idx_sys_archive_batch_policy",
                "uk_sys_archive_item_resource",
                "idx_sys_archive_item_restore");
        assertThat(indexes.get("uk_agent_message_attachment_object"))
                .contains("UNIQUE", "WHERE", "object_key IS NOT NULL");
        assertThat(indexes.get("uk_sys_storage_cleanup_active"))
                .contains("UNIQUE", "WHERE", "WAITING_RETENTION");
        assertThat(indexes.get("uk_sys_archive_batch_operation_task"))
                .contains("UNIQUE", "WHERE", "operation_task_id IS NOT NULL");
    }

    /**
     * 创建知识任务约束测试需要的最小知识库和文档。
     *
     * @param connection 数据库连接
     * @return 文档和嵌入模型主键
     */
    private KnowledgeFixture createKnowledgeFixture(Connection connection) throws SQLException {
        long providerId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_ai_provider (
                    name, provider_type, base_url, encrypted_api_key
                )
                VALUES (
                    '任务约束测试供应商', 'OPENAI_COMPATIBLE',
                    'https://example.invalid/v1', 'encrypted-key'
                )
                RETURNING id
                """);
        long embeddingModelConfigId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_model_config (
                    provider_id, name, capability, model_name, embedding_dimension
                )
                VALUES (
                    %d, '任务约束测试嵌入模型', 'EMBEDDING', 'test-embedding', 1024
                )
                RETURNING id
                """
                        .formatted(providerId));
        long knowledgeBaseId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_base (
                    name, embedding_model_config_id
                )
                VALUES ('任务约束测试知识库', %d)
                RETURNING id
                """
                        .formatted(embeddingModelConfigId));
        long documentId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_document (
                    knowledge_base_id, file_name, storage_type, bucket,
                    object_key, content_type
                )
                VALUES (
                    %d, 'constraint.txt', 'MINIO', 'test-bucket',
                    'constraint.txt', 'text/plain'
                )
                RETURNING id
                """
                        .formatted(knowledgeBaseId));
        return new KnowledgeFixture(documentId, embeddingModelConfigId);
    }

    /**
     * 创建消息引用约束测试需要的最小 Agent 会话。
     *
     * @param connection 数据库连接
     * @return 会话主键
     */
    private long createAgentConversationFixture(Connection connection) throws SQLException {
        long providerId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_ai_provider (
                    name, provider_type, base_url, encrypted_api_key
                )
                VALUES (
                    '引用约束测试供应商', 'OPENAI_COMPATIBLE',
                    'https://example.invalid/v1', 'encrypted-key'
                )
                RETURNING id
                """);
        long modelConfigId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_model_config (
                    provider_id, name, capability, model_name
                )
                VALUES (%d, '引用约束测试模型', 'CHAT', 'test-chat')
                RETURNING id
                """
                        .formatted(providerId));
        long agentId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_definition (
                    name, model_config_id, system_prompt
                )
                VALUES ('引用约束测试 Agent', %d, '请回答用户问题')
                RETURNING id
                """
                        .formatted(modelConfigId));
        return insertAndReturnId(
                connection,
                """
                INSERT INTO agent_conversation (
                    agent_id, workflow_source, workflow_version, session_id
                )
                VALUES (%d, 'PUBLISHED', 1, 'citation-constraint-session')
                RETURNING id
                """
                        .formatted(agentId));
    }

    /**
     * 在 V9 数据库中创建会话、消息和两类知识任务历史数据。
     *
     * @param connection V9 数据库连接
     * @return 历史数据主键
     */
    private HistoricalV9Fixture createHistoricalV9Fixture(Connection connection)
            throws SQLException {
        long providerId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_ai_provider (
                    name, provider_type, base_url, encrypted_api_key
                )
                VALUES (
                    '历史升级测试供应商', 'OPENAI_COMPATIBLE',
                    'https://example.invalid/v1', 'encrypted-key'
                )
                RETURNING id
                """);
        long embeddingModelConfigId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_model_config (
                    provider_id, name, capability, model_name, embedding_dimension
                )
                VALUES (
                    %d, '历史升级嵌入模型', 'EMBEDDING', 'history-embedding', 1024
                )
                RETURNING id
                """
                        .formatted(providerId));
        long chatModelConfigId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_model_config (
                    provider_id, name, capability, model_name
                )
                VALUES (%d, '历史升级对话模型', 'CHAT', 'history-chat')
                RETURNING id
                """
                        .formatted(providerId));
        long knowledgeBaseId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_base (
                    name, embedding_model_config_id
                )
                VALUES ('历史升级知识库', %d)
                RETURNING id
                """
                        .formatted(embeddingModelConfigId));
        long documentId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_document (
                    knowledge_base_id, file_name, storage_type, bucket,
                    object_key, content_type, processing_status
                )
                VALUES (
                    %d, 'history.txt', 'MINIO', 'history-bucket',
                    'history.txt', 'text/plain', 'AVAILABLE'
                )
                RETURNING id
                """
                        .formatted(knowledgeBaseId));
        long processJobId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_job (
                    document_id, job_type, stage, index_version
                )
                VALUES (%d, 'PROCESS_DOCUMENT', 'CHUNKING', 1)
                RETURNING id
                """
                        .formatted(documentId));
        long rebuildJobId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_job (
                    document_id, job_type, stage, index_version,
                    target_embedding_model_config_id
                )
                VALUES (%d, 'REBUILD_INDEX', 'COMPLETED', 2, %d)
                RETURNING id
                """
                        .formatted(documentId, embeddingModelConfigId));
        long agentId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_definition (
                    name, model_config_id, system_prompt
                )
                VALUES ('历史升级 Agent', %d, '请回答用户问题')
                RETURNING id
                """
                        .formatted(chatModelConfigId));
        long conversationId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_conversation (
                    agent_id, workflow_source, workflow_version, session_id
                )
                VALUES (%d, 'PUBLISHED', 1, 'historical-session')
                RETURNING id
                """
                        .formatted(agentId));
        long messageId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_message (
                    conversation_id, role, content
                )
                VALUES (%d, 'ASSISTANT', '历史回答')
                RETURNING id
                """
                        .formatted(conversationId));
        return new HistoricalV9Fixture(
                conversationId,
                messageId,
                processJobId,
                rebuildJobId,
                embeddingModelConfigId);
    }

    /**
     * 创建 V12 约束测试需要的 Agent、知识库、工具、会话和运行数据。
     *
     * @param connection 数据库连接
     * @return 智能体运营约束测试主键
     */
    private AgentOrchestrationFixture createAgentOrchestrationFixture(Connection connection)
            throws SQLException {
        long providerId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_ai_provider (
                    name, provider_type, base_url, encrypted_api_key
                )
                VALUES (
                    '编排约束测试供应商', 'OPENAI_COMPATIBLE',
                    'https://example.invalid/v1', 'encrypted-key'
                )
                RETURNING id
                """);
        long chatModelConfigId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_model_config (
                    provider_id, name, capability, model_name
                )
                VALUES (%d, '编排约束测试对话模型', 'CHAT', 'orchestration-chat')
                RETURNING id
                """
                        .formatted(providerId));
        long embeddingModelConfigId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_model_config (
                    provider_id, name, capability, model_name, embedding_dimension
                )
                VALUES (
                    %d, '编排约束测试嵌入模型', 'EMBEDDING',
                    'orchestration-embedding', 1024
                )
                RETURNING id
                """
                        .formatted(providerId));
        long userId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_user (username, password_hash)
                VALUES ('orchestration-admin', 'password-hash')
                RETURNING id
                """);
        long knowledgeBaseId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_base (name, embedding_model_config_id)
                VALUES ('编排约束测试知识库', %d)
                RETURNING id
                """
                        .formatted(embeddingModelConfigId));
        long agentId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_definition (
                    name, model_config_id, system_prompt, agent_type
                )
                VALUES (
                    '编排约束测试 Agent', %d, '请回答用户问题', 'CONVERSATION'
                )
                RETURNING id
                """
                        .formatted(chatModelConfigId));
        long toolId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_tool (
                    name, tool_type, http_method, url_template, allowed_hosts
                )
                VALUES (
                    '编排约束测试 HTTP 工具', 'HTTP', 'POST',
                    'https://example.invalid/tool', '["example.invalid"]'::JSONB
                )
                RETURNING id
                """);
        long conversationId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_conversation (
                    agent_id, workflow_source, workflow_version, session_id
                )
                VALUES (%d, 'DRAFT', 1, 'orchestration-constraint-session')
                RETURNING id
                """
                        .formatted(agentId));
        long runId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_run (
                    agent_id, workflow_source, workflow_version,
                    conversation_id, session_id
                )
                VALUES (
                    %d, 'DRAFT', 1, %d, 'orchestration-constraint-session'
                )
                RETURNING id
                """
                        .formatted(agentId, conversationId));
        long runNodeId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_run_node (
                    run_id, sequence_no, node_id, node_type
                )
                VALUES (%d, 1, 'knowledge', 'KNOWLEDGE')
                RETURNING id
                """
                        .formatted(runId));
        return new AgentOrchestrationFixture(
                agentId,
                userId,
                knowledgeBaseId,
                toolId,
                conversationId,
                runId,
                runNodeId);
    }

    /**
     * 创建 V14 约束测试需要的消息、发布版本、样本集和用户。
     *
     * @param connection 数据库连接
     * @return 质量与客服约束测试主键
     */
    private QualityFixture createQualityFixture(Connection connection) throws SQLException {
        AgentOrchestrationFixture base = createAgentOrchestrationFixture(connection);
        long createdByUserId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_user (username, password_hash)
                VALUES ('quality-creator', 'password-hash')
                RETURNING id
                """);
        long auditUserId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_user (username, password_hash)
                VALUES ('quality-auditor', 'password-hash')
                RETURNING id
                """);
        long publicationId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_publication (
                    agent_id, version_no, draft_workflow_version,
                    schema_version, snapshot_json
                )
                VALUES (%d, 1, 1, 2, '{}'::JSONB)
                RETURNING id
                """
                        .formatted(base.agentId()));
        long messageId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_message (conversation_id, role, content)
                VALUES (%d, 'ASSISTANT', '质量约束测试回答')
                RETURNING id
                """
                        .formatted(base.conversationId()));
        long datasetId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_evaluation_dataset (
                    name, created_by_user_id
                )
                VALUES ('质量约束测试样本集', %d)
                RETURNING id
                """
                        .formatted(createdByUserId));
        return new QualityFixture(
                base.agentId(),
                base.runId(),
                base.conversationId(),
                messageId,
                publicationId,
                datasetId,
                createdByUserId,
                auditUserId);
    }

    /**
     * 在 V11 数据库中创建 Agent 草稿、绑定、工具、运行和发布历史数据。
     *
     * @param connection V11 数据库连接
     * @return 历史数据主键
     */
    private HistoricalV11Fixture createHistoricalV11Fixture(Connection connection)
            throws SQLException {
        long providerId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_ai_provider (
                    name, provider_type, base_url, encrypted_api_key
                )
                VALUES (
                    'V11 历史升级供应商', 'OPENAI_COMPATIBLE',
                    'https://example.invalid/v1', 'encrypted-key'
                )
                RETURNING id
                """);
        long chatModelConfigId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_model_config (
                    provider_id, name, capability, model_name
                )
                VALUES (%d, 'V11 历史对话模型', 'CHAT', 'history-v11-chat')
                RETURNING id
                """
                        .formatted(providerId));
        long embeddingModelConfigId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_model_config (
                    provider_id, name, capability, model_name, embedding_dimension
                )
                VALUES (
                    %d, 'V11 历史嵌入模型', 'EMBEDDING', 'history-v11-embedding', 1024
                )
                RETURNING id
                """
                        .formatted(providerId));
        long knowledgeBaseId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_base (name, embedding_model_config_id)
                VALUES ('V11 历史知识库', %d)
                RETURNING id
                """
                        .formatted(embeddingModelConfigId));
        long createdByUserId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_user (username, password_hash)
                VALUES ('history-v11-operator', 'password-hash')
                RETURNING id
                """);
        long importBatchId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_import_batch (
                    knowledge_base_id, created_by_user_id, expires_at
                )
                VALUES (%d, %d, CURRENT_TIMESTAMP + INTERVAL '1 day')
                RETURNING id
                """
                        .formatted(knowledgeBaseId, createdByUserId));
        long documentId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_document (
                    knowledge_base_id, file_name, storage_type, bucket,
                    object_key, content_type, import_batch_id
                )
                VALUES (
                    %d, 'history-v11.txt', 'MINIO', 'history-v11',
                    'history-v11.txt', 'text/plain', %d
                )
                RETURNING id
                """
                        .formatted(knowledgeBaseId, importBatchId));
        long knowledgeJobId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_job (
                    document_id, job_type, stage, index_version
                )
                VALUES (%d, 'PROCESS_DOCUMENT', 'PARSING', 1)
                RETURNING id
                """
                        .formatted(documentId));
        long importJobId = insertAndReturnId(
                connection,
                """
                INSERT INTO knowledge_import_job (
                    batch_id, generation, job_type
                )
                VALUES (%d, 1, 'CONFIRM_BUILD')
                RETURNING id
                """
                        .formatted(importBatchId));
        long agentId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_definition (
                    name, model_config_id, system_prompt, draft_version, agent_type
                )
                VALUES (
                    'V11 历史 Agent', %d, '请回答用户问题', 1, 'CONVERSATION'
                )
                RETURNING id
                """
                        .formatted(chatModelConfigId));
        executeUpdate(
                connection,
                """
                INSERT INTO agent_conversation_draft (agent_id, version)
                VALUES (%d, 1)
                """
                        .formatted(agentId));
        executeUpdate(
                connection,
                """
                INSERT INTO agent_draft_knowledge_base (agent_id, knowledge_base_id)
                VALUES (%d, %d)
                """
                        .formatted(agentId, knowledgeBaseId));
        long toolId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_tool (
                    name, tool_type, http_method, url_template, allowed_hosts
                )
                VALUES (
                    'V11 历史工具', 'HTTP', 'GET',
                    'https://example.invalid/tool', '["example.invalid"]'::JSONB
                )
                RETURNING id
                """);
        executeUpdate(
                connection,
                """
                INSERT INTO agent_draft_tool (agent_id, tool_id)
                VALUES (%d, %d)
                """
                        .formatted(agentId, toolId));
        long runId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_run (
                    agent_id, workflow_source, workflow_version, session_id
                )
                VALUES (%d, 'DRAFT', 1, 'history-v11-session')
                RETURNING id
                """
                        .formatted(agentId));
        long publicationId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_publication (
                    agent_id, version_no, draft_workflow_version,
                    schema_version, snapshot_json
                )
                VALUES (%d, 1, 1, 1, '{}'::JSONB)
                RETURNING id
                """
                        .formatted(agentId));
        return new HistoricalV11Fixture(
                agentId,
                knowledgeBaseId,
                toolId,
                runId,
                publicationId,
                importBatchId,
                documentId,
                knowledgeJobId,
                importJobId);
    }

    /**
     * 在 V12 数据库中创建旧 Token、公开 Agent、会话、消息和运行历史数据。
     *
     * @param connection V12 数据库连接
     * @return 历史开放平台数据主键
     */
    private HistoricalV12OpenPlatformFixture createHistoricalV12OpenPlatformFixture(
            Connection connection) throws SQLException {
        String activeDigest = "a".repeat(64);
        String revokedDigest = "b".repeat(64);
        long providerId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_ai_provider (
                    name, provider_type, base_url, encrypted_api_key
                )
                VALUES (
                    'V12 开放平台升级供应商', 'OPENAI_COMPATIBLE',
                    'https://example.invalid/v1', 'encrypted-key'
                )
                RETURNING id
                """);
        long modelConfigId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_model_config (
                    provider_id, name, capability, model_name
                )
                VALUES (%d, 'V12 开放平台对话模型', 'CHAT', 'history-v12-chat')
                RETURNING id
                """
                        .formatted(providerId));
        long userId = insertAndReturnId(
                connection,
                """
                INSERT INTO sys_user (username, password_hash)
                VALUES ('history-v12-admin', 'password-hash')
                RETURNING id
                """);
        long agentId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_definition (
                    name, model_config_id, system_prompt, draft_version, agent_type
                )
                VALUES (
                    'V12 开放平台历史 Agent', %d, '请回答用户问题', 1, 'CONVERSATION'
                )
                RETURNING id
                """
                        .formatted(modelConfigId));
        insertAndReturnId(
                connection,
                """
                INSERT INTO agent_publication (
                    agent_id, version_no, draft_workflow_version,
                    schema_version, snapshot_json
                )
                VALUES (%d, 1, 1, 2, '{}'::JSONB)
                RETURNING id
                """
                        .formatted(agentId));
        long activeTokenId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_api_token (
                    agent_id, name, token_prefix, token_digest
                )
                VALUES (%d, '历史有效 Token', 'legacy-active', '%s')
                RETURNING id
                """
                        .formatted(agentId, activeDigest));
        long revokedTokenId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_api_token (
                    agent_id, name, token_prefix, token_digest, status, revoked_at
                )
                VALUES (
                    %d, '历史撤销 Token', 'legacy-revoked', '%s',
                    'REVOKED', CURRENT_TIMESTAMP
                )
                RETURNING id
                """
                        .formatted(agentId, revokedDigest));
        long conversationId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_conversation (
                    agent_id, workflow_source, workflow_version, session_id,
                    owner_user_id, conversation_scope
                )
                VALUES (
                    %d, 'PUBLISHED', 1, 'history-v12-open-session',
                    %d, 'PORTAL'
                )
                RETURNING id
                """
                        .formatted(agentId, userId));
        long messageId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_message (
                    conversation_id, role, content
                )
                VALUES (%d, 'ASSISTANT', 'V12 历史回答')
                RETURNING id
                """
                        .formatted(conversationId));
        long runId = insertAndReturnId(
                connection,
                """
                INSERT INTO agent_run (
                    agent_id, workflow_source, workflow_version,
                    conversation_id, request_id, session_id
                )
                VALUES (
                    %d, 'PUBLISHED', 1, %d,
                    'history-v12-request', 'history-v12-open-session'
                )
                RETURNING id
                """
                        .formatted(agentId, conversationId));
        return new HistoricalV12OpenPlatformFixture(
                agentId,
                activeTokenId,
                revokedTokenId,
                activeDigest,
                revokedDigest,
                conversationId,
                messageId,
                runId);
    }

    /**
     * 执行指定目标版本的 Flyway 迁移；目标为空时迁移到最新版本。
     *
     * @param postgres PostgreSQL 测试容器
     * @param targetVersion 目标版本，为空时迁移到最新版本
     */
    private void migrateDatabase(PostgreSQLContainer postgres, String targetVersion) {
        var configuration = Flyway.configure()
                .dataSource(
                        postgres.getJdbcUrl(),
                        postgres.getUsername(),
                        postgres.getPassword())
                .locations("filesystem:" + MIGRATION_DIRECTORY)
                .placeholders(Map.of("vectorDimension", "1024"));
        if (targetVersion != null) {
            configuration.target(targetVersion);
        }
        configuration.load().migrate();
    }

    /**
     * 断言 SQL 被指定数据库约束拒绝，并恢复到执行前的事务保存点。
     *
     * @param connection 数据库连接
     * @param sql 待执行 SQL
     * @param constraintName 预期触发的约束名称
     */
    private void assertStatementRejected(
            Connection connection,
            String sql,
            String constraintName) throws SQLException {
        Savepoint savepoint = connection.setSavepoint();
        try {
            assertThatThrownBy(() -> executeUpdate(connection, sql))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining(constraintName);
        } finally {
            connection.rollback(savepoint);
        }
    }

    /**
     * 执行更新 SQL 并返回受影响行数。
     *
     * @param connection 数据库连接
     * @param sql 更新 SQL
     * @return 受影响行数
     */
    private int executeUpdate(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
        }
    }

    /**
     * 执行带 RETURNING id 的新增 SQL 并返回主键。
     *
     * @param connection 数据库连接
     * @param sql 新增 SQL
     * @return 新增数据主键
     */
    private long insertAndReturnId(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getLong(1);
        }
    }

    /**
     * 验证迁移文件没有写入管理员、模型凭证或其他业务初始化数据。
     *
     * @param connection 数据库连接
     */
    private void assertNoInitialBusinessData(Connection connection) throws SQLException {
        Set<String> nonEmptyTables = querySingleColumn(
                connection,
                """
                SELECT table_name
                FROM (
                    SELECT 'sys_user' AS table_name, count(*) AS row_count FROM sys_user
                    UNION ALL
                    SELECT 'sys_ai_provider', count(*) FROM sys_ai_provider
                    UNION ALL
                    SELECT 'sys_model_config', count(*) FROM sys_model_config
                    UNION ALL
                    SELECT 'sys_audit_log', count(*) FROM sys_audit_log
                ) table_counts
                WHERE row_count > 0
                """);

        assertThat(nonEmptyTables).isEmpty();
    }

    /**
     * 查询指定类型约束的名称和数据库定义。
     *
     * @param connection 数据库连接
     * @param constraintType PostgreSQL 约束类型
     * @return 约束名称和定义
     */
    private Map<String, String> queryConstraintDefinitions(Connection connection, String constraintType)
            throws SQLException {
        return queryPairs(
                connection,
                """
                SELECT constraint_entry.conname, pg_get_constraintdef(constraint_entry.oid)
                FROM pg_constraint constraint_entry
                JOIN pg_class relation ON relation.oid = constraint_entry.conrelid
                JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                WHERE namespace.nspname = 'public'
                  AND relation.relname IN (
                      'sys_user',
                      'sys_ai_provider',
                      'sys_model_config',
                      'sys_audit_log'
                  )
                  AND constraint_entry.contype = '%s'
                """
                        .formatted(constraintType));
    }

    /**
     * 查询全部业务表指定类型约束的名称和数据库定义。
     *
     * @param connection 数据库连接
     * @param constraintType PostgreSQL 约束类型
     * @return 约束名称和定义
     */
    private Map<String, String> queryAllConstraintDefinitions(
            Connection connection,
            String constraintType) throws SQLException {
        return queryPairs(
                connection,
                """
                SELECT constraint_entry.conname, pg_get_constraintdef(constraint_entry.oid)
                FROM pg_constraint constraint_entry
                JOIN pg_class relation ON relation.oid = constraint_entry.conrelid
                JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                WHERE namespace.nspname = 'public'
                  AND relation.relname <> 'flyway_schema_history'
                  AND constraint_entry.contype = '%s'
                """
                        .formatted(constraintType));
    }

    /**
     * 查询 SQL 第一列并按集合返回。
     *
     * @param connection 数据库连接
     * @param sql 查询语句
     * @return 第一列值集合
     */
    private Set<String> querySingleColumn(Connection connection, String sql) throws SQLException {
        Set<String> values = new LinkedHashSet<>();
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)) {
            while (resultSet.next()) {
                values.add(resultSet.getString(1));
            }
        }
        return values;
    }

    /**
     * 查询 SQL 前两列并按键值对返回。
     *
     * @param connection 数据库连接
     * @param sql 查询语句
     * @return 第一列到第二列的映射
     */
    private Map<String, String> queryPairs(Connection connection, String sql) throws SQLException {
        Map<String, String> values = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)) {
            while (resultSet.next()) {
                values.put(resultSet.getString(1), resultSet.getString(2));
            }
        }
        return values;
    }

    /**
     * 判断注释是否至少包含一个中文汉字。
     *
     * @param value 待检查文本
     * @return 是否包含中文汉字
     */
    private boolean containsChinese(String value) {
        return value != null
                && value.codePoints()
                        .anyMatch(codePoint -> Character.UnicodeScript.of(codePoint)
                                == Character.UnicodeScript.HAN);
    }

    private record KnowledgeFixture(long documentId, long embeddingModelConfigId) {
    }

    private record HistoricalV9Fixture(
            long conversationId,
            long messageId,
            long processJobId,
            long rebuildJobId,
            long embeddingModelConfigId) {
    }

    private record AgentOrchestrationFixture(
            long agentId,
            long userId,
            long knowledgeBaseId,
            long toolId,
            long conversationId,
            long runId,
            long runNodeId) {
    }

    private record HistoricalV11Fixture(
            long agentId,
            long knowledgeBaseId,
            long toolId,
            long runId,
            long publicationId,
            long importBatchId,
            long documentId,
            long knowledgeJobId,
            long importJobId) {
    }

    private record HistoricalV12OpenPlatformFixture(
            long agentId,
            long activeTokenId,
            long revokedTokenId,
            String activeDigest,
            String revokedDigest,
            long conversationId,
            long messageId,
            long runId) {
    }

    private record QualityFixture(
            long agentId,
            long runId,
            long conversationId,
            long messageId,
            long publicationId,
            long datasetId,
            long createdByUserId,
            long auditUserId) {
    }
}
