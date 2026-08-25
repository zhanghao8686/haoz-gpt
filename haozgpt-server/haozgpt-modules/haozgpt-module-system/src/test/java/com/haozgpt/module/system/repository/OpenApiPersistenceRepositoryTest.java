package com.haozgpt.module.system.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelDecision;
import com.haozgpt.module.system.repository.OpenApiAccessLogRepository.AccessLogQuery;
import com.haozgpt.module.system.repository.OpenApiAccessLogRepository.AccessLogRecord;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookDeliveryQuery;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookSubscriptionRecord;
import com.haozgpt.module.system.service.OpenApiIdempotencyService;
import com.haozgpt.module.system.service.OperationTaskService;
import com.haozgpt.module.system.service.SystemOperationsTaskContributor;
import com.haozgpt.web.error.HaozGptProblemException;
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
import java.util.Set;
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
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

class OpenApiPersistenceRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.6-pg17"));
    private static final Path PROJECT_ROOT =
            Path.of(System.getProperty("basedir"), "..", "..", "..")
                    .toAbsolutePath()
                    .normalize();
    private static DataSource dataSource;

    private JdbcClient jdbcClient;
    private long apiKeyId;
    private long administratorId;

    /**
     * 启动 PostgreSQL 并执行开放平台依赖的全部迁移。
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
     * 清理额度和幂等记录并创建平台 Key。
     */
    @BeforeEach
    void prepareKey() {
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        TRUNCATE
                            sys_audit_log,
                            sys_api_idempotency_record,
                            sys_api_usage_window,
                            sys_api_key,
                            sys_user
                        RESTART IDENTITY CASCADE
                        """)
                .update();
        administratorId = jdbcClient.sql(
                        """
                        INSERT INTO sys_user (username, password_hash)
                        VALUES ('api-admin', 'hash')
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        apiKeyId = jdbcClient.sql(
                        """
                        INSERT INTO sys_api_key (
                            name, key_prefix, key_digest, scopes,
                            resource_scope, created_by_user_id
                        )
                        VALUES (
                            '并发测试', 'hzg_test_key', :digest,
                            '["AGENT_CHAT"]'::JSONB,
                            '{"agentIds":[3]}'::JSONB,
                            :userId
                        )
                        RETURNING id
                        """)
                .param("digest", "a".repeat(64))
                .param("userId", administratorId)
                .query(Long.class)
                .single();
    }

    /**
     * 验证并发请求只能原子占用配置数量的分钟额度。
     */
    @Test
    void consumesMinuteQuotaAtomically() throws Exception {
        OpenApiUsageRepository repository =
                new OpenApiUsageRepository(JdbcClient.create(dataSource));
        int taskCount = 12;
        CountDownLatch ready = new CountDownLatch(taskCount);
        CountDownLatch start = new CountDownLatch(1);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int index = 0; index < taskCount; index++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return repository.consume(apiKeyId, "MINUTE", 3, now);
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
    }

    /**
     * 验证每日额度按 UTC 重开窗口，额度拒绝会回滚分钟计数。
     */
    @Test
    void enforcesDailyQuotaAndRollsBackMinuteWindow() {
        OpenApiUsageRepository repository = new OpenApiUsageRepository(
                JdbcClient.create(dataSource),
                new DataSourceTransactionManager(dataSource));
        OffsetDateTime firstDay =
                OffsetDateTime.of(2026, 8, 20, 23, 59, 30, 0, ZoneOffset.UTC);

        assertThat(repository.consumeRequest(apiKeyId, 10, 2, firstDay)).isTrue();
        assertThat(repository.consumeRequest(apiKeyId, 10, 2, firstDay)).isTrue();
        assertThat(repository.consumeRequest(apiKeyId, 10, 2, firstDay)).isFalse();

        int minuteCount = jdbcClient.sql(
                        """
                        SELECT request_count
                        FROM sys_api_usage_window
                        WHERE api_key_id = :apiKeyId
                          AND window_type = 'MINUTE'
                        """)
                .param("apiKeyId", apiKeyId)
                .query(Integer.class)
                .single();
        assertThat(minuteCount).isEqualTo(2);

        assertThat(repository.consumeRequest(
                        apiKeyId,
                        10,
                        2,
                        firstDay.plusMinutes(1)))
                .isTrue();
    }

    /**
     * 验证同请求可重放，不同请求摘要使用同幂等键会冲突。
     */
    @Test
    void replaysSameIdempotentRequestAndRejectsDifferentPayload() {
        OpenApiIdempotencyService service = new OpenApiIdempotencyService(
                new OpenApiIdempotencyRepository(JdbcClient.create(dataSource)),
                new ObjectMapper());
        OpenApiRequestContext context = new OpenApiRequestContext(
                apiKeyId,
                "hzg_test_key",
                Set.of(OpenApiScope.AGENT_CHAT),
                Set.of(3L),
                Set.of(),
                null);
        OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1);

        var first = service.begin(
                context,
                "CREATE_CONVERSATION",
                "idem-1",
                java.util.Map.of("agentId", 3L, "title", "测试"),
                expiresAt);
        service.complete(
                first.recordId(),
                "CONVERSATION",
                "11",
                201,
                java.util.Map.of("conversationId", 11L));
        var replay = service.begin(
                context,
                "CREATE_CONVERSATION",
                "idem-1",
                java.util.Map.of("agentId", 3L, "title", "测试"),
                expiresAt);

        assertThat(replay.replay()).isTrue();
        assertThat(replay.responseStatus()).isEqualTo(201);
        assertThat(replay.responseSummary()).containsEntry("conversationId", 11);
        assertThatThrownBy(() -> service.begin(
                        context,
                        "CREATE_CONVERSATION",
                        "idem-1",
                        java.util.Map.of("agentId", 3L, "title", "其他"),
                        expiresAt))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(exception -> assertThat(
                                ((HaozGptProblemException) exception).status().value())
                        .isEqualTo(409));
    }

    /**
     * 验证失败记录允许相同请求立即重新领取，不等待二十四小时过期。
     */
    @Test
    void retriesFailedIdempotentRequestImmediately() {
        OpenApiIdempotencyService service = new OpenApiIdempotencyService(
                new OpenApiIdempotencyRepository(JdbcClient.create(dataSource)),
                new ObjectMapper());
        OpenApiRequestContext context = new OpenApiRequestContext(
                apiKeyId,
                "hzg_test_key",
                Set.of(OpenApiScope.AGENT_CHAT),
                Set.of(),
                Set.of(),
                null);
        OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1);
        java.util.Map<String, Object> request =
                java.util.Map.of("agentId", 3L, "title", "测试");

        var first = service.begin(
                context,
                "CREATE_CONVERSATION",
                "idem-retry",
                request,
                expiresAt);
        service.fail(
                first.recordId(),
                500,
                java.util.Map.of("type", "temporary-failure"));
        var retry = service.begin(
                context,
                "CREATE_CONVERSATION",
                "idem-retry",
                request,
                expiresAt);

        assertThat(retry.recordId()).isEqualTo(first.recordId());
        assertThat(retry.replay()).isFalse();
    }

    /**
     * 验证访问日志按请求链路、Key、路径和状态筛选并幂等补全。
     */
    @Test
    void savesAndFiltersOpenApiAccessLogs() {
        OpenApiAccessLogRepository repository =
                new OpenApiAccessLogRepository(jdbcClient);
        OffsetDateTime now =
                OffsetDateTime.of(2026, 8, 20, 8, 0, 0, 0, ZoneOffset.UTC);
        repository.save(accessLog(
                "request-1",
                "trace-1",
                "/api/open/v1/agents/{agentId}/conversations",
                401,
                now));
        repository.save(accessLog(
                "request-2",
                "trace-2",
                "/api/open/v1/knowledge-bases",
                201,
                now.plusSeconds(1)));
        repository.save(accessLog(
                "request-1",
                "trace-1",
                "/api/open/v1/agents/{agentId}/conversations",
                403,
                now.plusSeconds(2)));

        var page = repository.findPage(new AccessLogQuery(
                1,
                20,
                "request-1",
                "trace-1",
                apiKeyId,
                "/api/open/v1/agents/{agentId}/conversations",
                403));

        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items())
                .singleElement()
                .satisfies(record -> {
                    assertThat(record.requestId())
                            .isEqualTo("request-1");
                    assertThat(record.responseStatus())
                            .isEqualTo(403);
                    assertThat(record.errorSummary())
                            .isEqualTo("scope denied");
                });
    }

    /**
     * 验证 Webhook 租约互斥、过期接管、失败重试和投递分页。
     */
    @Test
    void leasesRetriesAndListsWebhookDeliveries() {
        WebhookRepository repository =
                new WebhookRepository(jdbcClient);
        WebhookSubscriptionRecord subscription = repository.create(
                new WebhookSubscriptionRecord(
                        null,
                        apiKeyId,
                        "运行完成通知",
                        "https://hooks.example.com/haozgpt",
                        "[\"agent.run.completed\"]",
                        "encrypted-secret",
                        "[\"hooks.example.com\"]",
                        "ENABLED",
                        null,
                        null));
        var delivery = repository.createDelivery(
                subscription.id(),
                "event-1",
                "agent.run.completed",
                "{\"runId\":31}");
        Instant firstClaimAt =
                delivery.availableAt().toInstant().plusSeconds(1);

        var first = repository.claimNext(
                "worker-1",
                firstClaimAt,
                Duration.ofSeconds(30));
        assertThat(first).isPresent();
        assertThat(repository.claimNext(
                        "worker-2",
                        firstClaimAt.plusSeconds(1),
                        Duration.ofSeconds(30)))
                .isEmpty();

        var reclaimed = repository.claimNext(
                "worker-2",
                firstClaimAt.plusSeconds(31),
                Duration.ofSeconds(30));
        assertThat(reclaimed).isPresent();
        assertThat(reclaimed.orElseThrow().attemptCount()).isEqualTo(2);
        assertThat(repository.fail(
                        reclaimed.orElseThrow(),
                        503,
                        "webhook-http-status-503",
                        firstClaimAt.plusSeconds(32),
                        Duration.ofMinutes(10),
                        true))
                .isTrue();
        assertThat(repository.claimNext(
                        "worker-3",
                        firstClaimAt.plus(Duration.ofMinutes(5)),
                        Duration.ofSeconds(30)))
                .isEmpty();

        var lastAttempt = repository.claimNext(
                "worker-3",
                firstClaimAt.plus(Duration.ofMinutes(11)),
                Duration.ofSeconds(30));
        assertThat(lastAttempt).isPresent();
        assertThat(lastAttempt.orElseThrow().attemptCount())
                .isEqualTo(3);
        assertThat(repository.fail(
                        lastAttempt.orElseThrow(),
                        400,
                        "webhook-http-status-400",
                        firstClaimAt
                                .plus(Duration.ofMinutes(11))
                                .plusSeconds(1),
                        Duration.ZERO,
                        false))
                .isTrue();
        assertThat(repository.retryDelivery(delivery.id()))
                .hasValueSatisfying(retried -> {
                    assertThat(retried.status()).isEqualTo("PENDING");
                    assertThat(retried.attemptCount()).isZero();
                });

        var page = repository.findDeliveryPage(
                new WebhookDeliveryQuery(
                        1,
                        20,
                        apiKeyId,
                        subscription.id(),
                        "PENDING"));
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items())
                .singleElement()
                .satisfies(item -> assertThat(item.eventId())
                        .isEqualTo("event-1"));
    }

    /**
     * 验证 Webhook 取消记录管理员、原因和时间，重复取消不追加审计。
     */
    @Test
    void auditsWebhookCancellationExactlyOnce() {
        WebhookRepository repository = new WebhookRepository(jdbcClient);
        WebhookSubscriptionRecord subscription = repository.create(
                new WebhookSubscriptionRecord(
                        null,
                        apiKeyId,
                        "取消审计通知",
                        "https://hooks.example.com/haozgpt",
                        "[\"agent.run.completed\"]",
                        "encrypted-secret",
                        "[\"hooks.example.com\"]",
                        "ENABLED",
                        null,
                        null));
        var delivery = repository.createDelivery(
                subscription.id(),
                "event-cancel",
                "agent.run.completed",
                "{\"runId\":31}");
        SystemOperationsTaskContributor contributor =
                new SystemOperationsTaskContributor(
                        mock(OperationTaskService.class),
                        repository);

        var accepted = contributor.cancel(
                "WEBHOOK_DELIVERY",
                delivery.id(),
                administratorId,
                "停止重复投递");
        var repeated = contributor.cancel(
                "WEBHOOK_DELIVERY",
                delivery.id(),
                administratorId,
                "重复取消");

        assertThat(accepted.decision()).isEqualTo(CancelDecision.ACCEPTED);
        assertThat(repeated.decision()).isEqualTo(CancelDecision.IDEMPOTENT);
        assertThat(jdbcClient.sql(
                                """
                                SELECT operator_user_id, reason, created_at
                                FROM sys_audit_log
                                WHERE operation = 'WEBHOOK_DELIVERY_CANCEL'
                                  AND target_type = 'WEBHOOK_DELIVERY'
                                  AND target_id = :targetId
                                """)
                        .param("targetId", Long.toString(delivery.id()))
                        .query((resultSet, rowNumber) -> new Object[]{
                                resultSet.getLong("operator_user_id"),
                                resultSet.getString("reason"),
                                resultSet.getObject(
                                        "created_at",
                                        OffsetDateTime.class)})
                        .list())
                .singleElement()
                .satisfies(audit -> {
                    assertThat(audit[0]).isEqualTo(administratorId);
                    assertThat(audit[1]).isEqualTo("停止重复投递");
                    assertThat(audit[2]).isNotNull();
                });
    }

    /**
     * 创建访问日志集成测试记录。
     *
     * @param requestId 请求标识
     * @param traceId Trace 标识
     * @param pathTemplate 路径模板
     * @param responseStatus 响应状态
     * @param createdAt 创建时间
     * @return 访问日志
     */
    private AccessLogRecord accessLog(
            String requestId,
            String traceId,
            String pathTemplate,
            int responseStatus,
            OffsetDateTime createdAt) {
        return new AccessLogRecord(
                null,
                "OPEN_API",
                apiKeyId,
                null,
                null,
                null,
                null,
                null,
                requestId,
                traceId,
                null,
                null,
                null,
                "POST",
                pathTemplate,
                responseStatus,
                responseStatus >= 400 ? "HIGH" : "LOW",
                23L,
                responseStatus >= 400
                        ? "open-api-scope-denied"
                        : null,
                responseStatus >= 400 ? "scope denied" : null,
                null,
                createdAt);
    }

    /**
     * 按版本顺序执行项目数据库迁移脚本。
     *
     * @param connection PostgreSQL 连接
     */
    private static void executeAllMigrations(Connection connection) throws Exception {
        List<Path> migrations;
        try (var paths = Files.list(PROJECT_ROOT.resolve("db/migration"))) {
            migrations = paths
                    .filter(path -> path.getFileName().toString().matches("V\\d+__.*\\.sql"))
                    .sorted(java.util.Comparator.comparingInt(
                            OpenApiPersistenceRepositoryTest::migrationVersion))
                    .toList();
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE EXTENSION IF NOT EXISTS vector");
        }
        for (Path migration : migrations) {
            if (!migration.getFileName().toString().startsWith("V3__")) {
                ScriptUtils.executeSqlScript(
                        connection,
                        new FileSystemResource(migration));
                continue;
            }
            String script = Files.readString(migration)
                    .replace("${vectorDimension}", "1024");
            try (Statement statement = connection.createStatement()) {
                for (String sql : script.split(";")) {
                    if (!sql.isBlank()) {
                        statement.execute(sql);
                    }
                }
            }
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
