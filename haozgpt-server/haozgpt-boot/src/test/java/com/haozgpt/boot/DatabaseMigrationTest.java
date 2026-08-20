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
    private static final Set<String> SYSTEM_TABLES =
            Set.of("sys_user", "sys_ai_provider", "sys_model_config", "sys_audit_log");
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
            "agent_conversation_draft");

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
                "1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11");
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
}
