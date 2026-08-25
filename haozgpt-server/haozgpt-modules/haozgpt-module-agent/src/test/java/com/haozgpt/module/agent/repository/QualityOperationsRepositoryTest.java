package com.haozgpt.module.agent.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.haozgpt.module.agent.repository.AnalyticsRepository.AnalyticsQuery;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationLease;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackHandlingUpdate;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackSubmission;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskCreate;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskPageQuery;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskUpdate;
import com.haozgpt.module.agent.repository.mapper.FeedbackMapper;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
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
import tools.jackson.databind.ObjectMapper;

class QualityOperationsRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.6-pg17"));
    private static final Path PROJECT_ROOT =
            Path.of(System.getProperty("basedir"), "..", "..", "..")
                    .toAbsolutePath()
                    .normalize();
    private static final String SUBJECT_A = "a".repeat(64);
    private static final String SUBJECT_B = "b".repeat(64);
    private static DataSource dataSource;

    private JdbcClient jdbcClient;
    private FeedbackRepository feedbackRepository;
    private AnalyticsRepository analyticsRepository;
    private EvaluationRepository evaluationRepository;
    private QualityTaskRepository qualityTaskRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private long administratorId;
    private long agentId;
    private long otherAgentId;
    private long channelId;
    private long otherChannelId;
    private long knowledgeBaseId;
    private long otherKnowledgeBaseId;
    private long conversationId;
    private long assistantMessageId;
    private long userMessageId;

    /**
     * 启动 PostgreSQL 并执行质量运营依赖的全部迁移。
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
     * 清理旧数据并创建统计和反馈测试事实。
     */
    @BeforeEach
    void prepareReferences() {
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        TRUNCATE
                            agent_quality_task,
                            agent_evaluation_result,
                            agent_evaluation_run,
                            agent_evaluation_sample,
                            agent_evaluation_dataset,
                            agent_message_feedback,
                            agent_run_knowledge_usage,
                            agent_run_node,
                            agent_message,
                            agent_run,
                            agent_conversation,
                            agent_channel_knowledge_base,
                            agent_channel,
                            agent_draft_knowledge_base,
                            knowledge_document,
                            knowledge_base,
                            agent_publication,
                            agent_definition,
                            sys_user,
                            sys_model_config,
                            sys_ai_provider
                        RESTART IDENTITY CASCADE
                        """)
                .update();
        administratorId = createAdministrator();
        long modelId = createModel();
        agentId = createAgent(modelId, "客服 Agent");
        otherAgentId = createAgent(modelId, "其他 Agent");
        knowledgeBaseId = createKnowledgeBase(modelId, "产品知识库");
        otherKnowledgeBaseId = createKnowledgeBase(modelId, "售后知识库");
        createDocument(knowledgeBaseId, "product.md");
        createDocument(otherKnowledgeBaseId, "service.md");
        bindKnowledgeBase(agentId, knowledgeBaseId);
        bindKnowledgeBase(agentId, otherKnowledgeBaseId);
        channelId = createChannel(agentId, "web-main", "WEB");
        otherChannelId = createChannel(otherAgentId, "web-other", "WEB");
        conversationId = createConversation(
                agentId, channelId, "PUBLIC", "session-a", SUBJECT_A);
        long otherConversationId = createConversation(
                otherAgentId, otherChannelId, "PUBLIC", "session-b", SUBJECT_B);

        long succeededHitRun = createRun(
                agentId,
                channelId,
                conversationId,
                "SUCCEEDED",
                true,
                2,
                1000,
                "2026-08-20T08:00:00Z");
        long succeededMissRun = createRun(
                agentId,
                channelId,
                conversationId,
                "SUCCEEDED",
                false,
                1,
                3000,
                "2026-08-20T09:00:00Z");
        createRun(
                agentId,
                channelId,
                conversationId,
                "FAILED",
                null,
                1,
                500,
                "2026-08-20T10:00:00Z");
        createRun(
                otherAgentId,
                otherChannelId,
                otherConversationId,
                "CANCELLED",
                null,
                0,
                null,
                "2026-08-20T11:00:00Z");
        addKnowledgeUsage(
                succeededHitRun, knowledgeBaseId, 3, 2, true);
        addKnowledgeUsage(
                succeededHitRun, otherKnowledgeBaseId, 2, 0, false);
        addKnowledgeUsage(
                succeededMissRun, knowledgeBaseId, 3, 0, false);
        userMessageId = createMessage(
                conversationId, null, "USER", "如何退款？");
        assistantMessageId = createMessage(
                conversationId,
                succeededHitRun,
                "ASSISTANT",
                "可以在订单页申请退款。");
        feedbackRepository = new FeedbackRepository(
                jdbcClient,
                mock(FeedbackMapper.class));
        analyticsRepository = new AnalyticsRepository(jdbcClient);
        evaluationRepository = new EvaluationRepository(
                jdbcClient,
                objectMapper);
        qualityTaskRepository = new QualityTaskRepository(jdbcClient);

        assertThat(administratorId).isPositive();
    }

    /**
     * 验证同一主体重复提交只更新当前反馈。
     */
    @Test
    void upsertsCurrentFeedbackForOwnedAssistantMessage() {
        var first = feedbackRepository.upsertPublicFeedback(
                        assistantMessageId,
                        conversationId,
                        channelId,
                        SUBJECT_A,
                        new FeedbackSubmission(
                                "DISLIKE",
                                "INACCURATE",
                                "退款时限不正确"))
                .orElseThrow();
        var updated = feedbackRepository.upsertPublicFeedback(
                        assistantMessageId,
                        conversationId,
                        channelId,
                        SUBJECT_A,
                        new FeedbackSubmission(
                                "LIKE",
                                null,
                                "修正后答案正确"))
                .orElseThrow();

        assertThat(updated.id()).isEqualTo(first.id());
        assertThat(updated.feedbackType()).isEqualTo("LIKE");
        assertThat(updated.category()).isNull();
        assertThat(updated.content()).isEqualTo("修正后答案正确");
        assertThat(jdbcClient.sql(
                                """
                                SELECT COUNT(*)
                                FROM agent_message_feedback
                                WHERE message_id = :messageId
                                  AND subject_key_hash = :subjectKeyHash
                                """)
                        .param("messageId", assistantMessageId)
                        .param("subjectKeyHash", SUBJECT_A)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    /**
     * 验证错误主体和非助手消息不能创建反馈。
     */
    @Test
    void rejectsFeedbackForWrongSubjectOrNonAssistantMessage() {
        assertThat(feedbackRepository.upsertPublicFeedback(
                        assistantMessageId,
                        conversationId,
                        channelId,
                        SUBJECT_B,
                        new FeedbackSubmission("DISLIKE", null, null)))
                .isEmpty();
        assertThat(feedbackRepository.upsertPublicFeedback(
                        userMessageId,
                        conversationId,
                        channelId,
                        SUBJECT_A,
                        new FeedbackSubmission("LIKE", null, null)))
                .isEmpty();
        assertThat(jdbcClient.sql(
                                "SELECT COUNT(*) FROM agent_message_feedback")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /**
     * 验证开放 API Key 只能反馈自己会话中的助手消息。
     */
    @Test
    void isolatesOpenFeedbackByApiKeySubject() {
        String openSubject = "c".repeat(64);
        long openConversationId = createConversation(
                agentId,
                null,
                "OPEN_API",
                "open-session",
                openSubject);
        long openRunId = createRun(
                agentId,
                null,
                openConversationId,
                "SUCCEEDED",
                null,
                1,
                800,
                "2026-08-20T12:00:00Z");
        long openMessageId = createMessage(
                openConversationId,
                openRunId,
                "ASSISTANT",
                "开放回答");

        assertThat(feedbackRepository.upsertOpenFeedback(
                        openMessageId,
                        SUBJECT_B,
                        Set.of(agentId),
                        new FeedbackSubmission("LIKE", null, null)))
                .isEmpty();
        assertThat(feedbackRepository.upsertOpenFeedback(
                        openMessageId,
                        openSubject,
                        Set.of(agentId),
                        new FeedbackSubmission("LIKE", null, null)))
                .get()
                .extracting(record -> record.conversationId())
                .isEqualTo(openConversationId);
    }

    /**
     * 验证开放反馈空 Agent 范围表示不限制且不会放宽会话归属。
     */
    @Test
    void allowsOpenFeedbackWithEmptyAgentScopeWithoutWeakeningOwnership() {
        String openSubject = "c".repeat(64);
        long openConversationId = createConversation(
                agentId,
                null,
                "OPEN_API",
                "open-unrestricted-session",
                openSubject);
        long openRunId = createRun(
                agentId,
                null,
                openConversationId,
                "SUCCEEDED",
                null,
                1,
                800,
                "2026-08-20T12:00:00Z");
        long openMessageId = createMessage(
                openConversationId,
                openRunId,
                "ASSISTANT",
                "开放回答");
        FeedbackSubmission submission =
                new FeedbackSubmission("LIKE", null, null);

        assertThat(feedbackRepository.upsertOpenFeedback(
                        openMessageId,
                        openSubject,
                        Set.of(otherAgentId),
                        submission))
                .isEmpty();
        assertThat(feedbackRepository.upsertOpenFeedback(
                        openMessageId,
                        SUBJECT_B,
                        Set.of(),
                        submission))
                .isEmpty();
        assertThat(feedbackRepository.upsertOpenFeedback(
                        assistantMessageId,
                        SUBJECT_A,
                        Set.of(),
                        submission))
                .isEmpty();
        assertThat(feedbackRepository.upsertOpenFeedback(
                        openMessageId,
                        openSubject,
                        Set.of(),
                        submission))
                .get()
                .extracting(record -> record.conversationId())
                .isEqualTo(openConversationId);
    }

    /**
     * 验证管理端可以把已有处理备注明确清空。
     */
    @Test
    void clearsFeedbackHandlingNotes() {
        long feedbackId = feedbackRepository.upsertPublicFeedback(
                        assistantMessageId,
                        conversationId,
                        channelId,
                        SUBJECT_A,
                        new FeedbackSubmission(
                                "DISLIKE",
                                "INACCURATE",
                                "退款时限不正确"))
                .orElseThrow()
                .id();
        feedbackRepository.updateHandling(
                        feedbackId,
                        administratorId,
                        new FeedbackHandlingUpdate(
                                "PROCESSING",
                                "等待知识修正",
                                "IN_PROGRESS",
                                "已创建优化任务"))
                .orElseThrow();

        var cleared = feedbackRepository.updateHandling(
                        feedbackId,
                        administratorId,
                        new FeedbackHandlingUpdate(
                                "RESOLVED",
                                null,
                                "COMPLETED",
                                null))
                .orElseThrow();

        assertThat(cleared.handlingNote()).isNull();
        assertThat(cleared.optimizationNote()).isNull();
        assertThat(jdbcClient.sql(
                                """
                                SELECT handling_note, optimization_note
                                FROM agent_message_feedback
                                WHERE id = :feedbackId
                                """)
                        .param("feedbackId", feedbackId)
                        .query((resultSet, rowNumber) -> java.util.Arrays.asList(
                                resultSet.getString("handling_note"),
                                resultSet.getString("optimization_note")))
                        .single())
                .containsExactly(null, null);
    }

    /**
     * 验证平台提问量不会因一次运行使用多个知识库而重复计数。
     */
    @Test
    void aggregatesRunsWithoutDoubleCountingKnowledgeUsages() {
        long feedbackId = feedbackRepository.upsertPublicFeedback(
                        assistantMessageId,
                        conversationId,
                        channelId,
                        SUBJECT_A,
                        new FeedbackSubmission("DISLIKE", "INACCURATE", null))
                .orElseThrow()
                .id();
        jdbcClient.sql(
                        """
                        UPDATE agent_message_feedback
                        SET created_at = :createdAt
                        WHERE id = :feedbackId
                        """)
                .param(
                        "createdAt",
                        OffsetDateTime.parse("2026-08-20T08:15:00Z"))
                .param("feedbackId", feedbackId)
                .update();

        var overview = analyticsRepository.findOverview(new AnalyticsQuery(
                OffsetDateTime.parse("2026-08-20T00:00:00Z"),
                OffsetDateTime.parse("2026-08-22T00:00:00Z"),
                null,
                null,
                null,
                null));

        assertThat(overview.knowledgeBaseCount()).isEqualTo(2);
        assertThat(overview.documentCount()).isEqualTo(2);
        assertThat(overview.questionCount()).isEqualTo(4);
        assertThat(overview.successfulAnswerCount()).isEqualTo(2);
        assertThat(overview.hitCount()).isEqualTo(1);
        assertThat(overview.noHitCount()).isEqualTo(1);
        assertThat(overview.modelCallCount()).isEqualTo(4);
        assertThat(overview.averageDurationMs()).isEqualTo(2000);
        assertThat(overview.feedbackCount()).isEqualTo(1);
        assertThat(overview.failedRunCount()).isEqualTo(1);
        assertThat(overview.cancelledRunCount()).isEqualTo(1);
    }

    /**
     * 验证无会话的后台评测运行不计入用户问答指标。
     */
    @Test
    void excludesDetachedEvaluationRunsFromQuestionMetrics() {
        createRun(
                agentId,
                null,
                null,
                "SUCCEEDED",
                false,
                2,
                900,
                "2026-08-20T12:30:00Z");

        var overview = analyticsRepository.findOverview(new AnalyticsQuery(
                OffsetDateTime.parse("2026-08-20T00:00:00Z"),
                OffsetDateTime.parse("2026-08-22T00:00:00Z"),
                null,
                null,
                null,
                null));

        assertThat(overview.questionCount()).isEqualTo(4);
        assertThat(overview.successfulAnswerCount()).isEqualTo(2);
        assertThat(overview.modelCallCount()).isEqualTo(4);
    }

    /**
     * 验证 Agent、渠道、知识库、主体和时间筛选使用同一运行事实。
     */
    @Test
    void filtersOverviewByAllSupportedDimensions() {
        List<AnalyticsQuery> queries = List.of(
                new AnalyticsQuery(null, null, agentId, null, null, null),
                new AnalyticsQuery(null, null, null, channelId, null, null),
                new AnalyticsQuery(
                        null, null, null, null, knowledgeBaseId, null),
                new AnalyticsQuery(null, null, null, null, null, SUBJECT_A),
                new AnalyticsQuery(
                        OffsetDateTime.parse("2026-08-20T08:30:00Z"),
                        OffsetDateTime.parse("2026-08-20T09:30:00Z"),
                        null,
                        null,
                        null,
                        null));

        assertThat(queries.stream()
                        .map(analyticsRepository::findOverview)
                        .map(result -> result.questionCount()))
                .containsExactly(3L, 3L, 2L, 3L, 1L);
    }

    /**
     * 验证按知识库筛选时使用该知识库自己的命中事实。
     */
    @Test
    void usesSelectedKnowledgeBaseHitFacts() {
        var overview = analyticsRepository.findOverview(new AnalyticsQuery(
                null,
                null,
                null,
                null,
                otherKnowledgeBaseId,
                null));

        assertThat(overview.questionCount()).isEqualTo(1);
        assertThat(overview.hitCount()).isZero();
        assertThat(overview.noHitCount()).isEqualTo(1);
    }

    /**
     * 验证样本变更递增版本且历史评测保留启动快照。
     */
    @Test
    void versionsSamplesAndKeepsEvaluationSnapshotsImmutable() {
        long datasetId = evaluationRepository.createDataset(
                        "退款评测",
                        "退款问答回归",
                        "ACTIVE",
                        administratorId)
                .id();
        long sampleId = evaluationRepository.addSample(
                        datasetId,
                        "如何退款？",
                        "在订单页申请退款",
                        objectMapper.createObjectNode(),
                        objectMapper.createArrayNode().add("退款"),
                        null)
                .id();
        long publicationId = createPublication(agentId, 1L);
        var run = evaluationRepository.createRun(
                datasetId,
                agentId,
                publicationId,
                "RULE",
                null,
                objectMapper.createObjectNode().put("mode", "CONTAINS"),
                administratorId);

        evaluationRepository.updateSample(
                datasetId,
                sampleId,
                "如何退款？",
                "联系客服退款",
                objectMapper.createObjectNode(),
                objectMapper.createArrayNode().add("售后"),
                true).orElseThrow();

        assertThat(evaluationRepository.findDataset(datasetId).orElseThrow()
                        .currentVersion())
                .isEqualTo(3L);
        assertThat(run.datasetVersion()).isEqualTo(2L);
        assertThat(evaluationRepository.findResults(run.id()))
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.sampleSnapshot()
                                    .path("expectedAnswer")
                                    .asText())
                            .isEqualTo("在订单页申请退款");
                    assertThat(result.sampleSnapshot()
                                    .path("tags")
                                    .get(0)
                                    .asText())
                            .isEqualTo("退款");
                });
    }

    /**
     * 验证过期评测租约可接管且单样本失败不终止整个批次。
     */
    @Test
    void reclaimsExpiredLeaseAndIsolatesFailedSamples() {
        long datasetId = evaluationRepository.createDataset(
                        "批量评测",
                        null,
                        "ACTIVE",
                        administratorId)
                .id();
        evaluationRepository.addSample(
                datasetId,
                "问题一",
                "答案一",
                objectMapper.createObjectNode(),
                objectMapper.createArrayNode(),
                null);
        evaluationRepository.addSample(
                datasetId,
                "问题二",
                "答案二",
                objectMapper.createObjectNode(),
                objectMapper.createArrayNode(),
                null);
        var run = evaluationRepository.createRun(
                datasetId,
                agentId,
                createPublication(agentId, 1L),
                "RULE",
                null,
                objectMapper.createObjectNode(),
                administratorId);
        Instant firstClaimAt = Instant.now().plusSeconds(1);
        EvaluationLease firstLease = evaluationRepository.claimNext(
                        "worker-a",
                        firstClaimAt,
                        Duration.ofSeconds(30))
                .orElseThrow();
        List<EvaluationRepository.EvaluationResultRecord> originalResults =
                evaluationRepository.findResults(run.id());
        long interruptedAgentRunId = createRun(
                agentId,
                null,
                null,
                "RUNNING",
                null,
                0,
                null,
                "2026-08-20T12:00:00Z");
        assertThat(evaluationRepository.attachAgentRun(
                firstLease,
                originalResults.get(0).id(),
                interruptedAgentRunId)).isTrue();

        EvaluationLease reclaimed = evaluationRepository.claimNext(
                        "worker-b",
                        firstClaimAt.plusSeconds(31),
                        Duration.ofMinutes(1))
                .orElseThrow();
        assertThat(jdbcClient.sql(
                                """
                                SELECT status = 'CANCELLED'
                                       AND error_type =
                                           'evaluation-lease-expired'
                                       AND error_summary =
                                           '评测租约过期，运行已取消'
                                       AND completed_at IS NOT NULL
                                       AND duration_ms >= 0
                                FROM agent_run
                                WHERE id = :runId
                                """)
                        .param("runId", interruptedAgentRunId)
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(evaluationRepository.findResults(run.id()))
                .filteredOn(result ->
                        result.id() == originalResults.get(0).id())
                .singleElement()
                .extracting(
                        EvaluationRepository.EvaluationResultRecord::agentRunId)
                .isNull();
        List<EvaluationRepository.EvaluationResultRecord> results =
                evaluationRepository.findPendingResults(reclaimed);
        assertThat(results).hasSize(2);
        evaluationRepository.failResult(
                reclaimed,
                results.get(0).id(),
                "样本回答失败");
        evaluationRepository.completeResult(
                reclaimed,
                results.get(1).id(),
                "答案二",
                null,
                BigDecimal.ONE,
                null,
                objectMapper.createObjectNode().put("matched", true));
        assertThat(evaluationRepository.finishRun(reclaimed)).isTrue();

        EvaluationLease finalLease = evaluationRepository.claimNext(
                        "worker-c",
                        firstClaimAt.plusSeconds(32),
                        Duration.ofMinutes(1))
                .orElseThrow();
        long failedResultId = evaluationRepository.findPendingResults(finalLease)
                .getFirst()
                .id();
        evaluationRepository.failResult(
                finalLease,
                failedResultId,
                "样本回答持续失败");
        evaluationRepository.finishRun(finalLease);

        var completed = evaluationRepository.findRun(run.id()).orElseThrow();
        assertThat(reclaimed.workerId()).isEqualTo("worker-b");
        assertThat(reclaimed.attemptCount())
                .isEqualTo(firstLease.attemptCount() + 1);
        assertThat(completed.status()).isEqualTo("SUCCEEDED");
        assertThat(completed.completedCount()).isEqualTo(1);
        assertThat(completed.failedCount()).isEqualTo(1);
    }

    /**
     * 验证评测耗尽尝试次数时取消并解绑旧 Agent 运行。
     */
    @Test
    void cancelsAgentRunWhenEvaluationAttemptsAreExhausted() {
        long datasetId = evaluationRepository.createDataset(
                        "耗尽评测",
                        null,
                        "ACTIVE",
                        administratorId)
                .id();
        evaluationRepository.addSample(
                datasetId,
                "待评测问题",
                "待评测答案",
                objectMapper.createObjectNode(),
                objectMapper.createArrayNode(),
                null);
        var run = evaluationRepository.createRun(
                datasetId,
                agentId,
                createPublication(agentId, 1L),
                "RULE",
                null,
                objectMapper.createObjectNode(),
                administratorId);
        Instant claimedAt = Instant.now().plusSeconds(1);
        EvaluationLease lease = evaluationRepository.claimNext(
                        "worker-a",
                        claimedAt,
                        Duration.ofMinutes(1))
                .orElseThrow();
        long resultId = evaluationRepository.findPendingResults(lease)
                .getFirst()
                .id();
        long agentRunId = createRun(
                agentId,
                null,
                null,
                "RUNNING",
                null,
                0,
                null,
                "2026-08-20T12:00:00Z");
        assertThat(evaluationRepository.attachAgentRun(
                lease,
                resultId,
                agentRunId)).isTrue();
        Instant exhaustedAt = claimedAt.plusSeconds(61);
        jdbcClient.sql(
                        """
                        UPDATE agent_evaluation_run
                        SET attempt_count = 3,
                            lease_until = :leaseUntil
                        WHERE id = :runId
                        """)
                .param("leaseUntil", exhaustedAt
                        .minusSeconds(1)
                        .atOffset(ZoneOffset.UTC))
                .param("runId", run.id())
                .update();

        assertThat(evaluationRepository.claimNext(
                "worker-b",
                exhaustedAt,
                Duration.ofMinutes(1))).isEmpty();

        assertThat(jdbcClient.sql(
                                """
                                SELECT status = 'CANCELLED'
                                       AND error_type =
                                           'evaluation-attempts-exhausted'
                                       AND completed_at IS NOT NULL
                                       AND duration_ms >= 0
                                FROM agent_run
                                WHERE id = :runId
                                """)
                        .param("runId", agentRunId)
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(evaluationRepository.findRun(run.id()).orElseThrow()
                        .status())
                .isEqualTo("FAILED");
        assertThat(evaluationRepository.findResults(run.id()))
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.status()).isEqualTo("FAILED");
                    assertThat(result.agentRunId()).isNull();
                });
    }

    /**
     * 验证自动评测样本失败后在剩余尝试次数内重新排队。
     */
    @Test
    void retriesFailedEvaluationResults() {
        long datasetId = evaluationRepository.createDataset(
                        "失败重试评测",
                        null,
                        "ACTIVE",
                        administratorId)
                .id();
        evaluationRepository.addSample(
                datasetId,
                "待重试问题",
                "待重试答案",
                objectMapper.createObjectNode(),
                objectMapper.createArrayNode(),
                null);
        var run = evaluationRepository.createRun(
                datasetId,
                agentId,
                createPublication(agentId, 1L),
                "RULE",
                null,
                objectMapper.createObjectNode(),
                administratorId);
        Instant claimedAt = Instant.now().plusSeconds(1);
        EvaluationLease firstLease = evaluationRepository.claimNext(
                        "worker-a",
                        claimedAt,
                        Duration.ofMinutes(1))
                .orElseThrow();
        long resultId = evaluationRepository.findPendingResults(firstLease)
                .getFirst()
                .id();

        assertThat(evaluationRepository.failResult(
                firstLease,
                resultId,
                "外部模型暂不可用")).isTrue();
        assertThat(evaluationRepository.finishRun(firstLease)).isTrue();
        assertThat(evaluationRepository.findRun(run.id()).orElseThrow()
                        .status())
                .isEqualTo("PENDING");

        EvaluationLease retryLease = evaluationRepository.claimNext(
                        "worker-b",
                        claimedAt.plusSeconds(1),
                        Duration.ofMinutes(1))
                .orElseThrow();
        assertThat(evaluationRepository.findPendingResults(retryLease))
                .extracting(EvaluationRepository.EvaluationResultRecord::id)
                .containsExactly(resultId);
    }

    /**
     * 验证取消评测会把未执行结果转为取消终态并保留待收敛运行关联。
     */
    @Test
    void cancelsPendingEvaluationResults() {
        long datasetId = evaluationRepository.createDataset(
                        "取消评测",
                        null,
                        "ACTIVE",
                        administratorId)
                .id();
        evaluationRepository.addSample(
                datasetId,
                "待取消问题",
                "待取消答案",
                objectMapper.createObjectNode(),
                objectMapper.createArrayNode(),
                null);
        var run = evaluationRepository.createRun(
                datasetId,
                agentId,
                createPublication(agentId, 1L),
                "RULE",
                null,
                objectMapper.createObjectNode(),
                administratorId);
        EvaluationLease lease = evaluationRepository.claimNext(
                        "worker-a",
                        Instant.now().plusSeconds(1),
                        Duration.ofMinutes(1))
                .orElseThrow();
        long resultId = evaluationRepository.findPendingResults(lease)
                .getFirst()
                .id();
        long agentRunId = createRun(
                agentId,
                null,
                null,
                "RUNNING",
                null,
                0,
                null,
                "2026-08-20T12:00:00Z");
        assertThat(evaluationRepository.attachAgentRun(
                lease,
                resultId,
                agentRunId)).isTrue();

        evaluationRepository.requestCancellation(
                run.id(),
                administratorId);

        assertThat(evaluationRepository.findRun(run.id()).orElseThrow()
                        .status())
                .isEqualTo("CANCELLED");
        assertThat(evaluationRepository.findResults(run.id()))
                .singleElement()
                .extracting(EvaluationRepository.EvaluationResultRecord::status)
                .isEqualTo("CANCELLED");
        assertThat(evaluationRepository.findActiveAgentRunIds(run.id()))
                .containsExactly(agentRunId);
        assertThat(evaluationRepository.scoreHuman(
                resultId,
                administratorId,
                BigDecimal.ONE)).isEmpty();
        assertThat(evaluationRepository.findResults(run.id()))
                .singleElement()
                .extracting(EvaluationRepository.EvaluationResultRecord::status)
                .isEqualTo("CANCELLED");
    }

    /**
     * 验证已取消结果不会被旧租约重新挂接 Agent 运行。
     */
    @Test
    void rejectsAgentRunAttachmentForCancelledResult() {
        long datasetId = evaluationRepository.createDataset(
                        "并发取消评测",
                        null,
                        "ACTIVE",
                        administratorId)
                .id();
        evaluationRepository.addSample(
                datasetId,
                "待取消问题",
                "待取消答案",
                objectMapper.createObjectNode(),
                objectMapper.createArrayNode(),
                null);
        var run = evaluationRepository.createRun(
                datasetId,
                agentId,
                createPublication(agentId, 1L),
                "RULE",
                null,
                objectMapper.createObjectNode(),
                administratorId);
        EvaluationLease lease = evaluationRepository.claimNext(
                        "worker-a",
                        Instant.now().plusSeconds(1),
                        Duration.ofMinutes(1))
                .orElseThrow();
        long resultId = evaluationRepository.findPendingResults(lease)
                .getFirst()
                .id();
        jdbcClient.sql(
                        """
                        UPDATE agent_evaluation_result
                        SET status = 'CANCELLED'
                        WHERE id = :resultId
                        """)
                .param("resultId", resultId)
                .update();
        long agentRunId = createRun(
                agentId,
                null,
                null,
                "RUNNING",
                null,
                0,
                null,
                "2026-08-20T12:00:00Z");

        assertThat(evaluationRepository.attachAgentRun(
                lease,
                resultId,
                agentRunId)).isFalse();
        assertThat(evaluationRepository.findResults(run.id()))
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.status()).isEqualTo("CANCELLED");
                    assertThat(result.agentRunId()).isNull();
                });
    }

    /**
     * 验证反馈来源可追溯到 Agent，质量任务可保存负责人、优先级和复测验收。
     */
    @Test
    void persistsTraceableQualityTaskLifecycle() {
        long feedbackId = feedbackRepository.upsertPublicFeedback(
                        assistantMessageId,
                        conversationId,
                        channelId,
                        SUBJECT_A,
                        new FeedbackSubmission(
                                "DISLIKE",
                                "INACCURATE",
                                "退款时限不正确"))
                .orElseThrow()
                .id();
        var source = qualityTaskRepository.findSource(
                        "FEEDBACK",
                        feedbackId)
                .orElseThrow();
        var created = qualityTaskRepository.createTask(
                new QualityTaskCreate(
                        "修正退款回答",
                        source.agentId(),
                        source.knowledgeBaseId(),
                        "FEEDBACK",
                        feedbackId,
                        "知识内容过期",
                        "更新退款时限并复测",
                        source.baselineScore(),
                        administratorId,
                        "HIGH",
                        LocalDate.parse("2026-08-30"),
                        "PENDING",
                        null,
                        administratorId));

        var completed = qualityTaskRepository.updateTask(
                        created.id(),
                        new QualityTaskUpdate(
                                "修正退款回答",
                                knowledgeBaseId,
                                "知识内容过期",
                                "更新退款时限并复测",
                                BigDecimal.ZERO,
                                BigDecimal.ONE,
                                null,
                                administratorId,
                                "URGENT",
                                LocalDate.parse("2026-08-25"),
                                "COMPLETED",
                                "知识更新后规则评测通过"))
                .orElseThrow();

        assertThat(source.agentId()).isEqualTo(agentId);
        assertThat(source.knowledgeBaseId()).isEqualTo(knowledgeBaseId);
        assertThat(source.question()).isEqualTo("如何退款？");
        assertThat(completed.status()).isEqualTo("COMPLETED");
        assertThat(completed.assigneeUserId()).isEqualTo(administratorId);
        assertThat(completed.baselineScore()).isEqualByComparingTo("0");
        assertThat(completed.retestScore()).isEqualByComparingTo("1");
        assertThat(completed.completedAt()).isNotNull();
        assertThat(qualityTaskRepository.findPage(
                                new QualityTaskPageQuery(
                                        1,
                                        20,
                                        agentId,
                                        "COMPLETED",
                                        "URGENT",
                                        administratorId))
                        .items())
                .extracting(QualityTaskRepository.QualityTaskRecord::id)
                .containsExactly(created.id());
    }

    /**
     * 创建管理员。
     *
     * @return 管理员主键
     */
    private long createAdministrator() {
        return jdbcClient.sql(
                        """
                        INSERT INTO sys_user (
                            username, password_hash, display_name, status
                        )
                        VALUES (
                            'admin', 'hash', '管理员', 'ENABLED'
                        )
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
    }

    /**
     * 创建聊天和嵌入共用测试模型。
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
                            '测试供应商', 'OPENAI_COMPATIBLE',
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
                            :providerId, '测试模型', 'EMBEDDING',
                            'test-embedding', 'ENABLED'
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
     * @param name Agent 名称
     * @return Agent 主键
     */
    private long createAgent(long modelId, String name) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_definition (
                            name, description, status, model_config_id,
                            system_prompt, draft_version, enabled
                        )
                        VALUES (
                            :name, NULL, 'DRAFT', :modelId,
                            '回答问题', 1, TRUE
                        )
                        RETURNING id
                        """)
                .param("name", name)
                .param("modelId", modelId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建不可变发布记录。
     *
     * @param targetAgentId Agent 主键
     * @param versionNo 发布版本号
     * @return 发布记录主键
     */
    private long createPublication(
            long targetAgentId,
            long versionNo) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_publication (
                            agent_id, version_no, draft_workflow_version,
                            schema_version, snapshot_json, status
                        )
                        VALUES (
                            :agentId, :versionNo, 1,
                            1, '{}'::JSONB, 'PUBLISHED'
                        )
                        RETURNING id
                        """)
                .param("agentId", targetAgentId)
                .param("versionNo", versionNo)
                .query(Long.class)
                .single();
    }

    /**
     * 创建知识库。
     *
     * @param modelId 嵌入模型主键
     * @param name 知识库名称
     * @return 知识库主键
     */
    private long createKnowledgeBase(long modelId, String name) {
        return jdbcClient.sql(
                        """
                        INSERT INTO knowledge_base (
                            name, embedding_model_config_id, status
                        )
                        VALUES (:name, :modelId, 'ACTIVE')
                        RETURNING id
                        """)
                .param("name", name)
                .param("modelId", modelId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建知识文档。
     *
     * @param knowledgeBaseId 知识库主键
     * @param fileName 文件名
     */
    private void createDocument(long knowledgeBaseId, String fileName) {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_document (
                            knowledge_base_id, file_name, storage_type,
                            bucket, object_key, content_type, processing_status
                        )
                        VALUES (
                            :knowledgeBaseId, :fileName, 'MINIO',
                            'knowledge', :fileName, 'text/markdown', 'AVAILABLE'
                        )
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("fileName", fileName)
                .update();
    }

    /**
     * 绑定 Agent 与知识库。
     *
     * @param targetAgentId Agent 主键
     * @param targetKnowledgeBaseId 知识库主键
     */
    private void bindKnowledgeBase(
            long targetAgentId,
            long targetKnowledgeBaseId) {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_draft_knowledge_base (
                            agent_id, knowledge_base_id
                        )
                        VALUES (:agentId, :knowledgeBaseId)
                        """)
                .param("agentId", targetAgentId)
                .param("knowledgeBaseId", targetKnowledgeBaseId)
                .update();
    }

    /**
     * 创建渠道。
     *
     * @param targetAgentId Agent 主键
     * @param channelKey 渠道标识
     * @param channelType 渠道类型
     * @return 渠道主键
     */
    private long createChannel(
            long targetAgentId,
            String channelKey,
            String channelType) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_channel (
                            channel_key, name, channel_type, agent_id,
                            publication_mode, status, access_policy
                        )
                        VALUES (
                            :channelKey, :channelKey, :channelType, :agentId,
                            'CURRENT', 'ENABLED', 'ANONYMOUS'
                        )
                        RETURNING id
                        """)
                .param("channelKey", channelKey)
                .param("channelType", channelType)
                .param("agentId", targetAgentId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建会话。
     *
     * @param targetAgentId Agent 主键
     * @param targetChannelId 渠道主键
     * @param scope 会话场景
     * @param sessionId 会话标识
     * @param subjectKeyHash 主体摘要
     * @return 会话主键
     */
    private long createConversation(
            long targetAgentId,
            Long targetChannelId,
            String scope,
            String sessionId,
            String subjectKeyHash) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version,
                            conversation_scope, session_id, owner_user_id,
                            title, channel_id, subject_type, subject_key_hash
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', 1,
                            :scope, :sessionId, NULL,
                            '测试会话', :channelId, 'EXTERNAL', :subjectKeyHash
                        )
                        RETURNING id
                        """)
                .param("agentId", targetAgentId)
                .param("scope", scope)
                .param("sessionId", sessionId)
                .param("channelId", targetChannelId)
                .param("subjectKeyHash", subjectKeyHash)
                .query(Long.class)
                .single();
    }

    /**
     * 创建运行事实。
     *
     * @param targetAgentId Agent 主键
     * @param targetChannelId 渠道主键
     * @param targetConversationId 可选会话主键
     * @param status 运行状态
     * @param knowledgeHit 知识命中事实
     * @param modelCallCount 模型调用数量
     * @param durationMs 耗时
     * @param startedAt 开始时间
     * @return 运行主键
     */
    private long createRun(
            long targetAgentId,
            Long targetChannelId,
            Long targetConversationId,
            String status,
            Boolean knowledgeHit,
            int modelCallCount,
            Integer durationMs,
            String startedAt) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version,
                            request_id, trace_id, session_id, conversation_id,
                            channel_id, status, knowledge_hit,
                            model_call_count, duration_ms, started_at,
                            completed_at, error_type, error_summary
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', 1,
                            :requestId, :requestId, :requestId, :conversationId,
                            :channelId, :status, :knowledgeHit,
                            :modelCallCount, :durationMs, :startedAt,
                            CASE WHEN :status = 'RUNNING' THEN NULL ELSE :startedAt END,
                            CASE WHEN :status = 'FAILED' THEN 'test-failure' ELSE NULL END,
                            CASE WHEN :status = 'FAILED' THEN '测试失败' ELSE NULL END
                        )
                        RETURNING id
                        """)
                .param("agentId", targetAgentId)
                .param("requestId", "run-" + targetAgentId + "-" + startedAt)
                .param("conversationId", targetConversationId)
                .param("channelId", targetChannelId)
                .param("status", status)
                .param("knowledgeHit", knowledgeHit)
                .param("modelCallCount", modelCallCount)
                .param("durationMs", durationMs)
                .param("startedAt", OffsetDateTime.parse(startedAt))
                .query(Long.class)
                .single();
    }

    /**
     * 创建知识使用事实。
     *
     * @param runId 运行主键
     * @param targetKnowledgeBaseId 知识库主键
     * @param retrievedCount 召回数量
     * @param hitCount 命中数量
     * @param usedInAnswer 是否进入回答
     */
    private void addKnowledgeUsage(
            long runId,
            long targetKnowledgeBaseId,
            int retrievedCount,
            int hitCount,
            boolean usedInAnswer) {
        long runNodeId = jdbcClient.sql(
                        """
                        INSERT INTO agent_run_node (
                            run_id, sequence_no, node_id, node_type,
                            status, completed_at, duration_ms
                        )
                        VALUES (
                            :runId,
                            (SELECT COUNT(*) + 1 FROM agent_run_node
                             WHERE run_id = :runId),
                            :nodeId, 'KNOWLEDGE',
                            'SUCCEEDED', CURRENT_TIMESTAMP, 10
                        )
                        RETURNING id
                        """)
                .param("runId", runId)
                .param("nodeId", "knowledge-" + targetKnowledgeBaseId)
                .query(Long.class)
                .single();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run_knowledge_usage (
                            run_id, run_node_id, knowledge_base_id,
                            retrieved_count, hit_count, citation_count,
                            used_in_answer
                        )
                        VALUES (
                            :runId, :runNodeId, :knowledgeBaseId,
                            :retrievedCount, :hitCount, :hitCount,
                            :usedInAnswer
                        )
                        """)
                .param("runId", runId)
                .param("runNodeId", runNodeId)
                .param("knowledgeBaseId", targetKnowledgeBaseId)
                .param("retrievedCount", retrievedCount)
                .param("hitCount", hitCount)
                .param("usedInAnswer", usedInAnswer)
                .update();
    }

    /**
     * 创建会话消息。
     *
     * @param targetConversationId 会话主键
     * @param runId 可选运行主键
     * @param role 消息角色
     * @param content 消息正文
     * @return 消息主键
     */
    private long createMessage(
            long targetConversationId,
            Long runId,
            String role,
            String content) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_message (
                            conversation_id, role, content, run_id
                        )
                        VALUES (
                            :conversationId, :role, :content, :runId
                        )
                        RETURNING id
                        """)
                .param("conversationId", targetConversationId)
                .param("role", role)
                .param("content", content)
                .param("runId", runId)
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
     * 按版本号顺序执行质量运营依赖的数据库迁移。
     *
     * @param connection 数据库连接
     */
    private static void executeAllMigrations(Connection connection) throws Exception {
        List<Path> migrations;
        try (var paths = Files.list(PROJECT_ROOT.resolve("db/migration"))) {
            migrations = paths
                    .filter(path -> path.getFileName().toString().matches("V\\d+__.*\\.sql"))
                    .sorted(Comparator.comparingInt(
                            QualityOperationsRepositoryTest::migrationVersion))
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
