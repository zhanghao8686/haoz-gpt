package com.haozgpt.module.agent.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationState;
import com.haozgpt.module.agent.service.AgentModelInvoker;
import com.haozgpt.module.agent.service.AgentRunSanitizer;
import com.haozgpt.module.agent.service.CustomerServiceService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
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
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

class CustomerServiceRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.6-pg17"));
    private static final Path PROJECT_ROOT =
            Path.of(System.getProperty("basedir"), "..", "..", "..")
                    .toAbsolutePath()
                    .normalize();
    private static DataSource dataSource;

    private JdbcClient jdbcClient;
    private CustomerServiceRepository repository;
    private DataSourceTransactionManager transactionManager;
    private long firstUserId;
    private long secondUserId;
    private long conversationId;

    /**
     * 启动 PostgreSQL 并执行人工客服依赖的全部迁移。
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
     * 清理旧数据并创建等待人工接管的会话。
     */
    @BeforeEach
    void prepareReferences() {
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        TRUNCATE
                            conversation_service_record,
                            agent_message,
                            agent_run,
                            agent_conversation,
                            agent_publication,
                            agent_definition,
                            sys_user,
                            sys_model_config,
                            sys_ai_provider
                        RESTART IDENTITY CASCADE
                        """)
                .update();
        firstUserId = createUser("service-a");
        secondUserId = createUser("service-b");
        long modelId = createModel();
        long agentId = createAgent(modelId);
        conversationId = createConversation(agentId);
        repository = new CustomerServiceRepository(
                jdbcClient,
                new ObjectMapper());
        transactionManager = new DataSourceTransactionManager(dataSource);
    }

    /**
     * 验证两个客服并发接管同一等待会话时只有一个事务成功。
     */
    @Test
    void allowsOnlyOneConcurrentClaim() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> claims = new ArrayList<>();
            claims.add(executor.submit(() ->
                    claimInTransaction(firstUserId, ready, start)));
            claims.add(executor.submit(() ->
                    claimInTransaction(secondUserId, ready, start)));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int succeeded = 0;
            for (Future<Boolean> claim : claims) {
                if (claim.get(10, TimeUnit.SECONDS)) {
                    succeeded++;
                }
            }
            assertThat(succeeded).isEqualTo(1);
        }

        var state = repository.findConversation(conversationId).orElseThrow();
        assertThat(state.serviceStatus()).isEqualTo("HUMAN");
        assertThat(state.assignedUserId()).isIn(firstUserId, secondUserId);
        assertThat(jdbcClient.sql(
                                """
                                SELECT COUNT(*)
                                FROM conversation_service_record
                                WHERE conversation_id = :conversationId
                                  AND action_type = 'CLAIMED'
                                """)
                        .param("conversationId", conversationId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    /**
     * 验证默认客服队列只返回等待人工或已接管会话。
     */
    @Test
    void listsOnlyActiveCustomerServiceConversationsByDefault() {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version,
                            session_id, title, conversation_scope,
                            subject_type, service_status
                        )
                        SELECT agent_id, 'PUBLISHED', 1, :sessionId, :title,
                               'CHANNEL', 'ANONYMOUS', :status
                        FROM agent_conversation
                        WHERE id = :conversationId
                        """)
                .param("conversationId", conversationId)
                .param("sessionId", "bot-session")
                .param("title", "机器人会话")
                .param("status", "BOT")
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version,
                            session_id, title, conversation_scope,
                            subject_type, service_status
                        )
                        SELECT agent_id, 'PUBLISHED', 1, :sessionId, :title,
                               'CHANNEL', 'ANONYMOUS', :status
                        FROM agent_conversation
                        WHERE id = :conversationId
                        """)
                .param("conversationId", conversationId)
                .param("sessionId", "ended-session")
                .param("title", "已结束会话")
                .param("status", "ENDED")
                .update();

        var page = repository.listConversations(1, 20, null, null);

        assertThat(page.total()).isOne();
        assertThat(page.items())
                .extracting(ConversationState::serviceStatus)
                .containsExactly("WAITING_HUMAN");
    }

    /**
     * 在独立事务中尝试接管会话。
     *
     * @param userId 客服用户主键
     * @param ready 就绪信号
     * @param start 开始信号
     * @return 是否接管成功
     */
    private boolean claimInTransaction(
            long userId,
            CountDownLatch ready,
            CountDownLatch start) throws InterruptedException {
        CustomerServiceService service = new CustomerServiceService(
                repository,
                () -> userId,
                mock(AgentModelInvoker.class),
                new AgentRunSanitizer(new ObjectMapper()),
                new ObjectMapper());
        ready.countDown();
        start.await();
        try {
            new TransactionTemplate(transactionManager)
                    .executeWithoutResult(status -> service.claim(conversationId));
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    /**
     * 创建客服用户。
     *
     * @param username 登录名
     * @return 用户主键
     */
    private long createUser(String username) {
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
                            name, provider_type, base_url, encrypted_api_key, status
                        )
                        VALUES (
                            '客服测试供应商', 'OPENAI_COMPATIBLE',
                            'https://example.com/v1', 'encrypted', 'ENABLED'
                        )
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name, status
                        )
                        VALUES (
                            :providerId, '客服测试模型', 'CHAT',
                            'test-chat', 'ENABLED'
                        )
                        RETURNING id
                        """)
                .param("providerId", providerId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建客服 Agent。
     *
     * @param modelId 模型主键
     * @return Agent 主键
     */
    private long createAgent(long modelId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_definition (
                            name, description, status, model_config_id,
                            system_prompt, draft_version, enabled
                        )
                        VALUES (
                            '客服 Agent', NULL, 'DRAFT', :modelId,
                            '回答问题', 1, TRUE
                        )
                        RETURNING id
                        """)
                .param("modelId", modelId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建等待接管会话。
     *
     * @param agentId Agent 主键
     * @return 会话主键
     */
    private long createConversation(long agentId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version,
                            conversation_scope, session_id, title,
                            subject_type, service_status
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', 1,
                            'PUBLIC', 'service-session', '退款咨询',
                            'ANONYMOUS', 'WAITING_HUMAN'
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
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
     * 按版本号顺序执行人工客服依赖的数据库迁移。
     *
     * @param connection 数据库连接
     */
    private static void executeAllMigrations(Connection connection) throws Exception {
        List<Path> migrations;
        try (var paths = Files.list(PROJECT_ROOT.resolve("db/migration"))) {
            migrations = paths
                    .filter(path -> path.getFileName().toString().matches("V\\d+__.*\\.sql"))
                    .sorted(Comparator.comparingInt(
                            CustomerServiceRepositoryTest::migrationVersion))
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
        return Integer.parseInt(filename.substring(1, filename.indexOf("__")));
    }
}
