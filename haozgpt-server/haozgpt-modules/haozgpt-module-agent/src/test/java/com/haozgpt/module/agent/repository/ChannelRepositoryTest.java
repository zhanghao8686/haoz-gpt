package com.haozgpt.module.agent.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class ChannelRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.6-pg17"));
    private static final Path PROJECT_ROOT =
            Path.of(System.getProperty("basedir"), "..", "..", "..")
                    .toAbsolutePath()
                    .normalize();
    private static DataSource dataSource;

    private JdbcClient jdbcClient;
    private ChannelRepository repository;
    private long agentId;
    private long channelId;

    /**
     * 启动 PostgreSQL 并执行渠道仓储依赖的迁移。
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
     * 清理旧数据并创建限流测试渠道。
     */
    @BeforeEach
    void prepareReferences() {
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        TRUNCATE
                            sys_open_api_access_log,
                            agent_channel_knowledge_base,
                            agent_channel,
                            agent_publication,
                            agent_definition,
                            sys_model_config,
                            sys_ai_provider
                        RESTART IDENTITY CASCADE
                        """)
                .update();
        long providerId = jdbcClient.sql(
                        """
                        INSERT INTO sys_ai_provider (
                            name, provider_type, base_url, encrypted_api_key, status
                        )
                        VALUES ('测试供应商', 'OPENAI_COMPATIBLE',
                                'https://example.com/v1', 'encrypted', 'ENABLED')
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        long modelId = jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name, status
                        )
                        VALUES (:providerId, '测试模型', 'CHAT', 'test-chat', 'ENABLED')
                        RETURNING id
                        """)
                .param("providerId", providerId)
                .query(Long.class)
                .single();
        agentId = jdbcClient.sql(
                        """
                        INSERT INTO agent_definition (
                            name, description, status, model_config_id,
                            system_prompt, draft_version, enabled
                        )
                        VALUES ('测试 Agent', NULL, 'DRAFT', :modelId, '回答问题', 1, TRUE)
                        RETURNING id
                        """)
                .param("modelId", modelId)
                .query(Long.class)
                .single();
        channelId = jdbcClient.sql(
                        """
                        INSERT INTO agent_channel (
                            channel_key, name, channel_type, agent_id,
                            publication_mode, status, access_policy,
                            rate_limit_per_minute, daily_quota
                        )
                        VALUES (
                            'quota-channel', '限流渠道', 'WEB', :agentId,
                            'CURRENT', 'ENABLED', 'ANONYMOUS', 3, 100
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .query(Long.class)
                .single();
        repository = new ChannelRepository(
                jdbcClient,
                null,
                new DataSourceTransactionManager(dataSource));
    }

    /**
     * 验证并发请求只允许配置数量的请求原子占用分钟额度。
     */
    @Test
    void consumesChannelMinuteQuotaAtomically() throws Exception {
        int taskCount = 12;
        CountDownLatch ready = new CountDownLatch(taskCount);
        CountDownLatch start = new CountDownLatch(1);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int index = 0; index < taskCount; index++) {
                String requestId = "quota-request-" + index;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return repository.consumeChannelQuota(
                            channelId,
                            3,
                            100,
                            requestId,
                            now);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int accepted = 0;
            for (Future<Boolean> future : futures) {
                if (future.get(10, TimeUnit.SECONDS)) {
                    accepted++;
                }
            }
            assertThat(accepted).isEqualTo(3);
        }

        assertThat(jdbcClient.sql(
                                """
                                SELECT COUNT(*)
                                FROM sys_open_api_access_log
                                WHERE channel_id = :channelId
                                """)
                        .param("channelId", channelId)
                        .query(Long.class)
                        .single())
                .isEqualTo(3L);

        jdbcClient.sql(
                        """
                        UPDATE sys_open_api_access_log
                        SET response_status = 200
                        WHERE channel_id = :channelId
                        """)
                .param("channelId", channelId)
                .update();
        assertThat(repository.consumeChannelQuota(
                        channelId,
                        3,
                        100,
                        "quota-after-completion",
                        now))
                .isFalse();
    }

    /**
     * 验证公开会话只能通过正确渠道和服务端会话标识查询。
     */
    @Test
    void isolatesPublicConversationByChannelAndSession() {
        long conversationId = createPublicConversation("session-a");
        long otherChannelId = jdbcClient.sql(
                        """
                        INSERT INTO agent_channel (
                            channel_key, name, channel_type, agent_id,
                            publication_mode, status, access_policy
                        )
                        VALUES (
                            'other-channel', '其他渠道', 'WEB', :agentId,
                            'CURRENT', 'ENABLED', 'ANONYMOUS'
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .query(Long.class)
                .single();

        assertThat(repository.findPublicConversation(
                        channelId,
                        conversationId,
                        "session-a"))
                .get()
                .satisfies(conversation -> {
                    assertThat(conversation.channelId()).isEqualTo(channelId);
                    assertThat(conversation.agentId()).isEqualTo(agentId);
                    assertThat(conversation.publicationVersion()).isEqualTo(2L);
                });
        assertThat(repository.findPublicConversation(
                        otherChannelId,
                        conversationId,
                        "session-a"))
                .isEmpty();
        assertThat(repository.findPublicConversation(
                        channelId,
                        conversationId,
                        "session-b"))
                .isEmpty();
    }

    /**
     * 验证公开消息恢复、运行归属和重新生成原问题查询。
     */
    @Test
    void restoresConversationMessagesAndRunOwnership() {
        long conversationId = createPublicConversation("session-a");
        long runId = jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version,
                            request_id, trace_id, session_id, conversation_id,
                            channel_id, status, final_output,
                            completed_at, duration_ms
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', 2,
                            'request-1', 'request-1', 'session-a',
                            :conversationId, :channelId, 'SUCCEEDED',
                            '每月 10 日发薪', CURRENT_TIMESTAMP, 320
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("conversationId", conversationId)
                .param("channelId", channelId)
                .query(Long.class)
                .single();
        long userMessageId = jdbcClient.sql(
                        """
                        INSERT INTO agent_message (
                            conversation_id, role, content
                        )
                        VALUES (
                            :conversationId, 'USER', '固定发薪日是几号？'
                        )
                        RETURNING id
                        """)
                .param("conversationId", conversationId)
                .query(Long.class)
                .single();
        long assistantMessageId = jdbcClient.sql(
                        """
                        INSERT INTO agent_message (
                            conversation_id, role, content, run_id, citations
                        )
                        VALUES (
                            :conversationId, 'ASSISTANT', '每月 10 日发薪',
                            :runId, '[{"documentName":"薪资制度.md"}]'::JSONB
                        )
                        RETURNING id
                        """)
                .param("conversationId", conversationId)
                .param("runId", runId)
                .query(Long.class)
                .single();

        assertThat(repository.findConversationMessages(conversationId))
                .hasSize(2)
                .satisfies(messages -> {
                    assertThat(messages.get(0).id()).isEqualTo(userMessageId);
                    assertThat(messages.get(0).status()).isEqualTo("completed");
                    assertThat(messages.get(1).id()).isEqualTo(assistantMessageId);
                    assertThat(messages.get(1).status()).isEqualTo("completed");
                    assertThat(messages.get(1).requestId()).isEqualTo("request-1");
                    assertThat(messages.get(1).durationMs()).isEqualTo(320L);
                    assertThat(messages.get(1).citationsJson())
                            .contains("薪资制度.md");
                });
        assertThat(repository.isRunOwnedByConversation(conversationId, runId))
                .isTrue();
        assertThat(repository.isRunOwnedByConversation(conversationId + 1, runId))
                .isFalse();
        assertThat(repository.findUserMessageBeforeAssistant(
                        conversationId,
                        assistantMessageId))
                .contains("固定发薪日是几号？");
        assertThat(repository.findUserMessageBeforeAssistant(
                        conversationId,
                        userMessageId))
                .isEmpty();
    }

    /**
     * 验证同一渠道外部事件只创建一次访问事实并返回已有运行。
     */
    @Test
    void reservesCallbackEventOnlyOnce() {
        long conversationId = createPublicConversation("callback-session");
        long runId = createRun(conversationId, "callback-request-1");
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        var first = repository.reserveCallbackEvent(
                channelId,
                agentId,
                "external-event-1",
                "callback-request-1",
                "a".repeat(64),
                "b".repeat(64),
                3,
                100,
                now);
        repository.attachCallbackRun(
                "callback-request-1",
                conversationId,
                runId,
                202);
        var duplicate = repository.reserveCallbackEvent(
                channelId,
                agentId,
                "external-event-1",
                "callback-request-2",
                "a".repeat(64),
                "b".repeat(64),
                3,
                100,
                now);

        assertThat(first.accepted()).isTrue();
        assertThat(duplicate.accepted()).isFalse();
        assertThat(duplicate.runId()).isEqualTo(runId);
        assertThat(jdbcClient.sql(
                                """
                                SELECT COUNT(*)
                                FROM sys_open_api_access_log
                                WHERE channel_id = :channelId
                                  AND external_event_id = 'external-event-1'
                                """)
                        .param("channelId", channelId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    /**
     * 验证官方回复任务按租约领取并在第三次失败后终止。
     */
    @Test
    void retriesChannelReplyDeliveryAtMostThreeTimes() {
        long conversationId = createPublicConversation("delivery-session");
        long runId = createRun(conversationId, "delivery-request-1");
        long messageId = jdbcClient.sql(
                        """
                        INSERT INTO agent_message (
                            conversation_id, role, content, run_id
                        )
                        VALUES (
                            :conversationId, 'ASSISTANT', '测试回复', :runId
                        )
                        RETURNING id
                        """)
                .param("conversationId", conversationId)
                .param("runId", runId)
                .query(Long.class)
                .single();
        ChannelReplyDeliveryRepository deliveryRepository =
                new ChannelReplyDeliveryRepository(jdbcClient);
        deliveryRepository.createWaiting(
                channelId,
                conversationId,
                runId,
                "encrypted-context");
        deliveryRepository.activate(runId, messageId);
        Instant now = Instant.now();

        for (int attempt = 1; attempt <= 3; attempt++) {
            var claimed = deliveryRepository.claimNext(
                            "worker-a",
                            now.plusSeconds(attempt * 10L),
                            Duration.ofMinutes(1))
                    .orElseThrow();
            assertThat(claimed.attemptCount()).isEqualTo(attempt);
            deliveryRepository.fail(
                    claimed,
                    503,
                    "官方渠道暂时不可用",
                    now.plusSeconds(attempt * 10L + 1),
                    Duration.ofSeconds(1),
                    true);
        }

        assertThat(deliveryRepository.claimNext(
                        "worker-b",
                        now.plusSeconds(60),
                        Duration.ofMinutes(1)))
                .isEmpty();
        assertThat(jdbcClient.sql(
                                """
                                SELECT status
                                FROM agent_channel_reply_delivery
                                WHERE run_id = :runId
                                """)
                        .param("runId", runId)
                        .query(String.class)
                        .single())
                .isEqualTo("FAILED");
    }

    /**
     * 创建公开渠道会话。
     *
     * @param sessionId 服务端会话标识
     * @return 会话主键
     */
    private long createPublicConversation(String sessionId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version,
                            conversation_scope, session_id, channel_id,
                            subject_type, subject_key_hash
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', 2, 'PUBLIC', :sessionId,
                            :channelId, 'ANONYMOUS',
                            repeat('a', 64)
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("sessionId", sessionId)
                .param("channelId", channelId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建关联渠道会话的运行。
     *
     * @param conversationId 会话主键
     * @param requestId 请求标识
     * @return 运行主键
     */
    private long createRun(
            long conversationId,
            String requestId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version,
                            request_id, trace_id, session_id, conversation_id,
                            channel_id, status
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', 2,
                            :requestId, :requestId, 'callback-session',
                            :conversationId, :channelId, 'RUNNING'
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("requestId", requestId)
                .param("conversationId", conversationId)
                .param("channelId", channelId)
                .query(Long.class)
                .single();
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
     * 按版本号顺序执行渠道仓储依赖的数据库迁移。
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
    }
}
