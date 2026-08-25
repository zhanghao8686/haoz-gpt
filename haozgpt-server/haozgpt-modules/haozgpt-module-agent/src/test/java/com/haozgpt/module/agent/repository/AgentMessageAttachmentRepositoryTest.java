package com.haozgpt.module.agent.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Comparator;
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

class AgentMessageAttachmentRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(
                    "pgvector/pgvector:0.8.6-pg17"));
    private static final Path PROJECT_ROOT =
            Path.of(System.getProperty("basedir"), "..", "..", "..")
                    .toAbsolutePath()
                    .normalize();
    private static DataSource dataSource;

    private JdbcClient jdbcClient;
    private AgentMessageAttachmentRepository repository;
    private long ownerUserId;
    private long otherUserId;
    private long conversationId;
    private long otherConversationId;
    private long userMessageId;
    private long assistantMessageId;
    private long otherMessageId;
    private long asrConfigurationId;
    private long ttsConfigurationId;

    /**
     * 启动 PostgreSQL 并执行包含 V15 的全部迁移。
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
     * 清理旧数据并创建两个管理员各自拥有的门户会话。
     */
    @BeforeEach
    void prepareReferences() {
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        TRUNCATE
                            agent_message_attachment,
                            sys_external_service_config,
                            agent_message,
                            agent_conversation,
                            agent_publication,
                            agent_definition,
                            sys_model_config,
                            sys_ai_provider,
                            sys_user
                        RESTART IDENTITY CASCADE
                        """)
                .update();
        repository = new AgentMessageAttachmentRepository(jdbcClient);
        ownerUserId = createAdministrator("owner");
        otherUserId = createAdministrator("other");
        long modelId = createModel();
        long agentId = createAgent(modelId);
        conversationId = createPortalConversation(
                agentId,
                ownerUserId,
                "session-owner");
        otherConversationId = createPortalConversation(
                agentId,
                otherUserId,
                "session-other");
        userMessageId = createMessage(conversationId, "USER", "语音问题");
        assistantMessageId = createMessage(
                conversationId,
                "ASSISTANT",
                "文本回答");
        otherMessageId = createMessage(
                otherConversationId,
                "ASSISTANT",
                "其他回答");
        asrConfigurationId = createExternalService(
                ownerUserId,
                "ASR",
                "ASR 测试配置");
        ttsConfigurationId = createExternalService(
                ownerUserId,
                "TTS",
                "TTS 测试配置");
    }

    /**
     * 验证 nullable 时长和转写字段可写入，并且批量查询只返回可用附件。
     */
    @Test
    void persistsNullableFieldsAndListsOnlyAvailableAttachments() {
        StoredObject output = storedObject(
                "agent-audio/output/answer.mp3",
                "audio/mpeg",
                3L);
        long attachmentId = repository.createAvailable(
                assistantMessageId,
                "ASSISTANT",
                "AUDIO_OUTPUT",
                output,
                ttsConfigurationId,
                null,
                null);
        repository.createFailedOutput(
                otherMessageId,
                ttsConfigurationId,
                "语音合成失败");

        var available = repository.findAvailableByMessageIds(
                List.of(assistantMessageId, otherMessageId));

        assertThat(available).hasSize(1);
        assertThat(available.getFirst()).satisfies(attachment -> {
            assertThat(attachment.id()).isEqualTo(attachmentId);
            assertThat(attachment.messageId()).isEqualTo(assistantMessageId);
            assertThat(attachment.durationMs()).isNull();
            assertThat(attachment.transcriptText()).isNull();
            assertThat(attachment.objectKey()).isEqualTo(output.objectKey());
        });
        assertThat(repository.findAvailableByMessageIds(List.of())).isEmpty();
    }

    /**
     * 验证用户和助手消息角色不匹配时不会创建语音附件。
     */
    @Test
    void rejectsAttachmentWhenMessageRoleDoesNotMatch() {
        StoredObject input = storedObject(
                "agent-audio/input/question.webm",
                "audio/webm",
                5L);

        assertThatThrownBy(() -> repository.createAvailable(
                        assistantMessageId,
                        "USER",
                        "AUDIO_INPUT",
                        input,
                        asrConfigurationId,
                        "如何退款？",
                        1200L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("语音附件消息角色不匹配");

        assertThat(repository.findAvailableByMessageIds(
                        List.of(assistantMessageId)))
                .isEmpty();
    }

    /**
     * 验证附件查询同时限制会话场景、会话主键和当前管理员。
     */
    @Test
    void findsOnlyAudioOwnedByCurrentPortalAdministrator() {
        long attachmentId = repository.createAvailable(
                userMessageId,
                "USER",
                "AUDIO_INPUT",
                storedObject(
                        "agent-audio/input/question.webm",
                        "audio/webm",
                        5L),
                asrConfigurationId,
                "如何退款？",
                1200L);

        assertThat(repository.findOwnedPortalAttachment(
                        attachmentId,
                        conversationId,
                        ownerUserId))
                .isPresent();
        assertThat(repository.findOwnedPortalAttachment(
                        attachmentId,
                        conversationId,
                        otherUserId))
                .isEmpty();
        assertThat(repository.findOwnedPortalAttachment(
                        attachmentId,
                        otherConversationId,
                        ownerUserId))
                .isEmpty();
    }

    /**
     * 验证治理查询只返回可用且对象定位完整的语音附件。
     */
    @Test
    void listsOnlyAvailableAudioStorageReferences() {
        long availableId = repository.createAvailable(
                assistantMessageId,
                "ASSISTANT",
                "AUDIO_OUTPUT",
                storedObject(
                        "agent-audio/output/governance.mp3",
                        "audio/mpeg",
                        7L),
                ttsConfigurationId,
                null,
                null);
        repository.createFailedOutput(
                otherMessageId,
                ttsConfigurationId,
                "语音合成失败");

        assertThat(repository.findAvailableStorageReferences())
                .singleElement()
                .satisfies(reference -> {
                    assertThat(reference.attachmentId()).isEqualTo(availableId);
                    assertThat(reference.storageType()).isEqualTo("MINIO");
                    assertThat(reference.bucket()).isEqualTo("haozgpt");
                    assertThat(reference.objectKey())
                            .isEqualTo("agent-audio/output/governance.mp3");
                    assertThat(reference.contentSize()).isEqualTo(7L);
                });
    }

    /**
     * 创建管理员。
     *
     * @param username 登录名
     * @return 管理员主键
     */
    private long createAdministrator(String username) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_user (
                            username, password_hash, display_name, status
                        )
                        VALUES (:username, 'hash', :username, 'ENABLED')
                        RETURNING id
                        """)
                .param("username", username)
                .query(Long.class)
                .single();
    }

    /**
     * 创建聊天模型。
     *
     * @return 模型主键
     */
    private long createModel() {
        long providerId = jdbcClient.sql(
                        """
                        INSERT INTO sys_ai_provider (
                            name, provider_type, base_url,
                            encrypted_api_key, status
                        )
                        VALUES (
                            '语音附件测试供应商',
                            'OPENAI_COMPATIBLE',
                            'https://example.com/v1',
                            'encrypted',
                            'ENABLED'
                        )
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability,
                            model_name, status
                        )
                        VALUES (
                            :providerId,
                            '语音附件测试模型',
                            'CHAT',
                            'test-chat',
                            'ENABLED'
                        )
                        RETURNING id
                        """)
                .param("providerId", providerId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建 Agent。
     *
     * @param modelId 模型主键
     * @return Agent 主键
     */
    private long createAgent(long modelId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_definition (
                            name, status, model_config_id,
                            system_prompt, draft_version, enabled
                        )
                        VALUES (
                            '语音附件测试 Agent',
                            'DRAFT',
                            :modelId,
                            '回答问题',
                            1,
                            TRUE
                        )
                        RETURNING id
                        """)
                .param("modelId", modelId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建管理员门户会话。
     *
     * @param agentId Agent 主键
     * @param ownerId 管理员主键
     * @param sessionId 会话标识
     * @return 会话主键
     */
    private long createPortalConversation(
            long agentId,
            long ownerId,
            String sessionId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version,
                            conversation_scope, session_id, owner_user_id,
                            title, subject_type
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', 1,
                            'PORTAL', :sessionId, :ownerId,
                            '语音测试会话', 'ADMIN'
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("sessionId", sessionId)
                .param("ownerId", ownerId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建会话消息。
     *
     * @param targetConversationId 会话主键
     * @param role 消息角色
     * @param content 消息正文
     * @return 消息主键
     */
    private long createMessage(
            long targetConversationId,
            String role,
            String content) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_message (
                            conversation_id, role, content
                        )
                        VALUES (:conversationId, :role, :content)
                        RETURNING id
                        """)
                .param("conversationId", targetConversationId)
                .param("role", role)
                .param("content", content)
                .query(Long.class)
                .single();
    }

    /**
     * 创建启用的语音外部服务配置。
     *
     * @param creatorId 创建管理员主键
     * @param serviceType 服务类型
     * @param name 配置名称
     * @return 配置主键
     */
    private long createExternalService(
            long creatorId,
            String serviceType,
            String name) {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_external_service_config (
                            name, service_type, provider_code, base_url,
                            encrypted_credential, config_schema_version,
                            config_json, status, created_by_user_id
                        )
                        VALUES (
                            :name, :serviceType, 'GENERIC_HTTP',
                            'https://speech.example.com',
                            'encrypted', 1, '{}'::JSONB,
                            'ENABLED', :creatorId
                        )
                        RETURNING id
                        """)
                .param("name", name)
                .param("serviceType", serviceType)
                .param("creatorId", creatorId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建对象存储元数据。
     *
     * @param objectKey 对象键
     * @param contentType 媒体类型
     * @param size 字节数
     * @return 对象元数据
     */
    private StoredObject storedObject(
            String objectKey,
            String contentType,
            long size) {
        return new StoredObject(
                StorageType.MINIO,
                "haozgpt",
                objectKey,
                contentType,
                size,
                "etag");
    }

    /**
     * 执行根目录中的一份迁移 SQL。
     *
     * @param connection 数据库连接
     * @param fileName 迁移文件名
     */
    private static void executeMigration(
            Connection connection,
            String fileName) {
        Path migration = PROJECT_ROOT.resolve("db/migration").resolve(fileName);
        if (!fileName.startsWith("V3__")) {
            ScriptUtils.executeSqlScript(
                    connection,
                    new FileSystemResource(migration));
            return;
        }
        try {
            String script = Files.readString(migration)
                    .replace("${vectorDimension}", "1024");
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
     * 按版本号顺序执行全部数据库迁移。
     *
     * @param connection 数据库连接
     */
    private static void executeAllMigrations(Connection connection)
            throws Exception {
        List<Path> migrations;
        try (var paths = Files.list(PROJECT_ROOT.resolve("db/migration"))) {
            migrations = paths
                    .filter(path -> path.getFileName()
                            .toString()
                            .matches("V\\d+__.*\\.sql"))
                    .sorted(Comparator.comparingInt(
                            AgentMessageAttachmentRepositoryTest
                                    ::migrationVersion))
                    .toList();
        }
        for (Path migration : migrations) {
            executeMigration(connection, migration.getFileName().toString());
        }
    }

    /**
     * 解析迁移文件版本号。
     *
     * @param migration 迁移文件
     * @return 数字版本
     */
    private static int migrationVersion(Path migration) {
        String filename = migration.getFileName().toString();
        return Integer.parseInt(
                filename.substring(1, filename.indexOf("__")));
    }
}
