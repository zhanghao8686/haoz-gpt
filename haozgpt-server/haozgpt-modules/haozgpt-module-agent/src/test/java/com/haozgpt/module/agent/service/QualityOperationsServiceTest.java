package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.AnalyticsRepository;
import com.haozgpt.module.agent.repository.EvaluationRepository;
import com.haozgpt.module.agent.repository.EvaluationRepository.FeedbackSampleSource;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationRunRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository.SampleRecord;
import com.haozgpt.module.agent.repository.FeedbackRepository;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackHandlingUpdate;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackRecord;
import com.haozgpt.module.agent.repository.PublicationRepository;
import com.haozgpt.module.agent.repository.PublicationRepository.PublicationRecord;
import com.haozgpt.module.agent.repository.QualityTaskRepository;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskCreate;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskRecord;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskSource;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskUpdate;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import tools.jackson.databind.ObjectMapper;

class QualityOperationsServiceTest {

    @Mock
    private FeedbackRepository feedbackRepository;

    @Mock
    private AnalyticsRepository analyticsRepository;

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    @Mock
    private EvaluationRepository evaluationRepository;

    @Mock
    private PublicationRepository publicationRepository;

    @Mock
    private AgentRunService agentRunService;

    @Mock
    private QualityTaskRepository qualityTaskRepository;

    private FeedbackService feedbackService;
    private AnalyticsService analyticsService;
    private EvaluationService evaluationService;
    private QualityTaskService qualityTaskService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 创建质量运营服务和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        analyticsService = new AnalyticsService(analyticsRepository);
        evaluationService = new EvaluationService(
                evaluationRepository,
                publicationRepository,
                agentRunService,
                currentAdministratorApi);
        qualityTaskService = new QualityTaskService(
                qualityTaskRepository,
                currentAdministratorApi);
        feedbackService = new FeedbackService(
                feedbackRepository,
                currentAdministratorApi,
                evaluationService,
                qualityTaskService);
    }

    /**
     * 验证运营处理人只能来自当前管理员会话。
     */
    @Test
    void recordsCurrentAdministratorWhenHandlingFeedback() {
        FeedbackService.FeedbackHandlingCommand command =
                new FeedbackService.FeedbackHandlingCommand(
                        21L,
                        "RESOLVED",
                        "已修正知识内容",
                        "COMPLETED",
                        "复测通过");
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(feedbackRepository.updateHandling(
                        21L,
                        7L,
                        new FeedbackHandlingUpdate(
                                "RESOLVED",
                                "已修正知识内容",
                                "COMPLETED",
                                "复测通过")))
                .thenReturn(Optional.of(feedback()));

        assertThat(feedbackService.handle(command).id()).isEqualTo(21L);

        verify(currentAdministratorApi).currentAdministratorId();
        verify(feedbackRepository).updateHandling(
                21L,
                7L,
                new FeedbackHandlingUpdate(
                        "RESOLVED",
                        "已修正知识内容",
                        "COMPLETED",
                        "复测通过"));
    }

    /**
     * 验证不存在的反馈使用不泄露归属的 404。
     */
    @Test
    void hidesMissingFeedbackAsNotFound() {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(feedbackRepository.updateHandling(
                        404L,
                        7L,
                        new FeedbackHandlingUpdate(
                                "PROCESSING",
                                null,
                                "PENDING",
                                null)))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> feedbackService.handle(
                        new FeedbackService.FeedbackHandlingCommand(
                                404L,
                                "PROCESSING",
                                null,
                                "PENDING",
                                null)))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(
                        ((HaozGptProblemException) error).type())
                        .isEqualTo("feedback-not-found"));
    }

    /**
     * 验证统计时间结束值必须晚于开始值。
     */
    @Test
    void rejectsReversedAnalyticsRange() {
        assertThatThrownBy(() -> analyticsService.overview(
                        new AnalyticsService.AnalyticsOverviewQuery(
                                OffsetDateTime.parse("2026-08-21T09:00:00Z"),
                                OffsetDateTime.parse("2026-08-21T08:00:00Z"),
                                null,
                                null,
                                null,
                                null)))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(
                        ((HaozGptProblemException) error).type())
                        .isEqualTo("analytics-range-invalid"));
    }

    /**
     * 验证启动评测固定指定发布记录并记录当前管理员。
     */
    @Test
    void startsEvaluationWithFixedPublicationAndAdministrator() {
        var config = objectMapper.createObjectNode().put("prompt", "评分");
        PublicationRecord publication = new PublicationRecord(
                91L,
                3L,
                5L,
                4L,
                2,
                "{}",
                "SUPERSEDED",
                Instant.parse("2026-08-20T08:00:00Z"));
        EvaluationRunRecord run = evaluationRun();
        when(publicationRepository.findPublication(3L, 5L))
                .thenReturn(Optional.of(publication));
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(evaluationRepository.createRun(
                        4L,
                        3L,
                        91L,
                        "LLM",
                        11L,
                        config,
                        7L))
                .thenReturn(run);

        assertThat(evaluationService.start(
                        new EvaluationService.EvaluationRunCommand(
                                4L,
                                3L,
                                5L,
                                "LLM",
                                11L,
                                config))
                        .id())
                .isEqualTo(31L);

        verify(publicationRepository).findPublication(3L, 5L);
        verify(evaluationRepository).createRun(
                4L,
                3L,
                91L,
                "LLM",
                11L,
                config,
                7L);
    }

    /**
     * 验证管理员取消评测时向关联 Agent 运行传递取消人和稳定原因。
     */
    @Test
    void administrativelyCancelsActiveEvaluationAgentRuns() {
        EvaluationRunRecord run = evaluationRun();
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(evaluationRepository.findActiveAgentRunIds(31L))
                .thenReturn(List.of(81L, 82L));
        when(evaluationRepository.requestCancellation(31L, 7L))
                .thenReturn(true);
        when(evaluationRepository.findRun(31L)).thenReturn(Optional.of(run));

        assertThat(evaluationService.cancel(31L)).isEqualTo(run);

        var cancellationOrder =
                inOrder(evaluationRepository, agentRunService);
        cancellationOrder.verify(evaluationRepository)
                .requestCancellation(31L, 7L);
        cancellationOrder.verify(evaluationRepository)
                .findActiveAgentRunIds(31L);
        cancellationOrder.verify(agentRunService)
                .requestAdministrativeCancellation(
                81L,
                7L,
                "管理员取消评测运行");
        cancellationOrder.verify(agentRunService)
                .requestAdministrativeCancellation(
                82L,
                7L,
                "管理员取消评测运行");
    }

    /**
     * 验证评测方式和评测模型组合不合法时在写库前拒绝。
     */
    @Test
    void rejectsInvalidEvaluationModelCombination() {
        assertThatThrownBy(() -> evaluationService.start(
                        new EvaluationService.EvaluationRunCommand(
                                4L,
                                3L,
                                5L,
                                "RULE",
                                11L,
                                objectMapper.createObjectNode())))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(
                        ((HaozGptProblemException) error).type())
                        .isEqualTo("evaluation-command-invalid"));
    }

    /**
     * 验证质量任务从来源继承 Agent、基线分并记录当前管理员。
     */
    @Test
    void createsQualityTaskFromTraceableSource() {
        QualityTaskSource source =
                new QualityTaskSource(
                        3L,
                        null,
                        BigDecimal.ZERO,
                        "如何退款？",
                        "SUCCEEDED");
        QualityTaskService.QualityTaskCreateCommand command =
                new QualityTaskService.QualityTaskCreateCommand(
                        "修正退款回答",
                        null,
                        null,
                        "FEEDBACK",
                        21L,
                        "知识过期",
                        "更新知识并复测",
                        null,
                        9L,
                        "HIGH",
                        LocalDate.parse("2026-08-30"),
                        "PENDING",
                        null);
        when(qualityTaskRepository.findSource("FEEDBACK", 21L))
                .thenReturn(Optional.of(source));
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(qualityTaskRepository.createTask(new QualityTaskCreate(
                        "修正退款回答",
                        3L,
                        null,
                        "FEEDBACK",
                        21L,
                        "知识过期",
                        "更新知识并复测",
                        BigDecimal.ZERO,
                        9L,
                        "HIGH",
                        LocalDate.parse("2026-08-30"),
                        "PENDING",
                        null,
                        7L)))
                .thenReturn(qualityTask());

        assertThat(qualityTaskService.create(command).agentId()).isEqualTo(3L);
    }

    /**
     * 验证反馈转样本从反馈事实读取问题并保留来源主键。
     */
    @Test
    void convertsFeedbackToEvaluationSample() {
        var knowledgeScope = objectMapper.createObjectNode();
        var tags = objectMapper.createArrayNode().add("退款");
        SampleRecord sample = evaluationSample();
        when(evaluationRepository.findFeedbackSampleSource(21L))
                .thenReturn(Optional.of(new FeedbackSampleSource(
                        21L,
                        3L,
                        "如何退款？",
                        "请在订单页申请退款",
                        "答案不准确")));
        when(evaluationRepository.addSample(
                        4L,
                        "如何退款？",
                        "在订单页申请退款",
                        knowledgeScope,
                        tags,
                        21L))
                .thenReturn(sample);

        assertThat(feedbackService.convertToSample(
                        21L,
                        new FeedbackService.FeedbackSampleConversionCommand(
                                4L,
                                "在订单页申请退款",
                                knowledgeScope,
                                tags)))
                .isEqualTo(sample);
    }

    /**
     * 验证反馈转质量任务固定反馈来源，不能由请求伪造来源类型。
     */
    @Test
    void convertsFeedbackToQualityTask() {
        QualityTaskSource source =
                new QualityTaskSource(
                        3L,
                        8L,
                        BigDecimal.ZERO,
                        "如何退款？",
                        null);
        when(qualityTaskRepository.findSource("FEEDBACK", 21L))
                .thenReturn(Optional.of(source));
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(qualityTaskRepository.createTask(new QualityTaskCreate(
                        "如何退款？",
                        3L,
                        8L,
                        "FEEDBACK",
                        21L,
                        "知识过期",
                        "更新知识并复测",
                        BigDecimal.ZERO,
                        9L,
                        "HIGH",
                        LocalDate.parse("2026-08-30"),
                        "PENDING",
                        null,
                        7L)))
                .thenReturn(qualityTask());

        assertThat(feedbackService.convertToQualityTask(
                        21L,
                        new FeedbackService.FeedbackQualityTaskConversionCommand(
                                null,
                                null,
                                "知识过期",
                                "更新知识并复测",
                                9L,
                                "HIGH",
                                LocalDate.parse("2026-08-30"),
                                "PENDING",
                                null))
                        .id())
                .isEqualTo(41L);
    }

    /**
     * 验证人工任务创建时保留请求中的基线分。
     */
    @Test
    void keepsRequestedBaselineScoreForManualTask() {
        BigDecimal baselineScore = new BigDecimal("0.40");
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(qualityTaskRepository.createTask(new QualityTaskCreate(
                        "修正退款回答",
                        3L,
                        null,
                        "MANUAL",
                        null,
                        "知识过期",
                        "更新知识并复测",
                        baselineScore,
                        9L,
                        "HIGH",
                        LocalDate.parse("2026-08-30"),
                        "PENDING",
                        null,
                        7L)))
                .thenReturn(qualityTask());

        qualityTaskService.create(
                new QualityTaskService.QualityTaskCreateCommand(
                        "修正退款回答",
                        3L,
                        null,
                        "MANUAL",
                        null,
                        "知识过期",
                        "更新知识并复测",
                        baselineScore,
                        9L,
                        "HIGH",
                        LocalDate.parse("2026-08-30"),
                        "PENDING",
                        null));

        verify(qualityTaskRepository).createTask(new QualityTaskCreate(
                "修正退款回答",
                3L,
                null,
                "MANUAL",
                null,
                "知识过期",
                "更新知识并复测",
                baselineScore,
                9L,
                "HIGH",
                LocalDate.parse("2026-08-30"),
                "PENDING",
                null,
                7L));
    }

    /**
     * 验证复测必须引用成功结果并使用其最终分。
     */
    @Test
    void requiresSuccessfulRetestAndUsesItsFinalScore() {
        when(qualityTaskRepository.findById(41L))
                .thenReturn(Optional.of(qualityTask()));
        when(qualityTaskRepository.findSource("EVALUATION_RESULT", 61L))
                .thenReturn(Optional.of(new QualityTaskSource(
                        3L,
                        null,
                        new BigDecimal("0.80"),
                        "如何退款？",
                        "SUCCEEDED")));
        when(qualityTaskRepository.updateTask(
                        41L,
                        new QualityTaskUpdate(
                                "修正退款回答",
                                null,
                                "知识过期",
                                "更新知识并复测",
                                BigDecimal.ZERO,
                                new BigDecimal("0.80"),
                                61L,
                                9L,
                                "HIGH",
                                LocalDate.parse("2026-08-30"),
                                "COMPLETED",
                                "复测通过")))
                .thenReturn(Optional.of(qualityTask()));

        qualityTaskService.update(
                41L,
                new QualityTaskService.QualityTaskUpdateCommand(
                        "修正退款回答",
                        null,
                        "知识过期",
                        "更新知识并复测",
                        null,
                        null,
                        61L,
                        9L,
                        "HIGH",
                        LocalDate.parse("2026-08-30"),
                        "COMPLETED",
                        "复测通过"));

        verify(qualityTaskRepository).updateTask(
                41L,
                new QualityTaskUpdate(
                        "修正退款回答",
                        null,
                        "知识过期",
                        "更新知识并复测",
                        BigDecimal.ZERO,
                        new BigDecimal("0.80"),
                        61L,
                        9L,
                        "HIGH",
                        LocalDate.parse("2026-08-30"),
                        "COMPLETED",
                        "复测通过"));
    }

    /**
     * 验证失败评测结果不能用于复测验收。
     */
    @Test
    void rejectsFailedRetestResult() {
        when(qualityTaskRepository.findById(41L))
                .thenReturn(Optional.of(qualityTask()));
        when(qualityTaskRepository.findSource("EVALUATION_RESULT", 61L))
                .thenReturn(Optional.of(new QualityTaskSource(
                        3L,
                        null,
                        null,
                        "如何退款？",
                        "FAILED")));

        assertThatThrownBy(() -> qualityTaskService.update(
                        41L,
                        new QualityTaskService.QualityTaskUpdateCommand(
                                "修正退款回答",
                                null,
                                "知识过期",
                                "更新知识并复测",
                                null,
                                null,
                                61L,
                                9L,
                                "HIGH",
                                LocalDate.parse("2026-08-30"),
                                "COMPLETED",
                                "复测通过")))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(
                        ((HaozGptProblemException) error).type())
                        .isEqualTo("quality-task-command-invalid"));
    }

    /**
     * 验证完成时不能通过提交空分数清除既有评分口径。
     */
    @Test
    void cannotClearExistingScoringBasisWhenCompleting() {
        when(qualityTaskRepository.findById(41L))
                .thenReturn(Optional.of(qualityTask()));

        assertThatThrownBy(() -> qualityTaskService.update(
                        41L,
                        new QualityTaskService.QualityTaskUpdateCommand(
                                "修正退款回答",
                                null,
                                "知识过期",
                                "更新知识并复测",
                                null,
                                null,
                                null,
                                9L,
                                "HIGH",
                                LocalDate.parse("2026-08-30"),
                                "COMPLETED",
                                "复测通过")))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(
                        ((HaozGptProblemException) error).type())
                        .isEqualTo("quality-task-command-invalid"));
    }

    /**
     * 验证完成质量任务必须提供验收记录和成对评分。
     */
    @Test
    void rejectsIncompleteQualityTaskAcceptance() {
        when(qualityTaskRepository.findById(41L))
                .thenReturn(Optional.of(qualityTask()));

        assertThatThrownBy(() -> qualityTaskService.update(
                        41L,
                        new QualityTaskService.QualityTaskUpdateCommand(
                                "修正退款回答",
                                null,
                                "知识过期",
                                "更新知识并复测",
                                BigDecimal.ZERO,
                                null,
                                null,
                                9L,
                                "HIGH",
                                LocalDate.parse("2026-08-30"),
                                "COMPLETED",
                                null)))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(
                        ((HaozGptProblemException) error).type())
                        .isEqualTo("quality-task-command-invalid"));
    }

    /**
     * 创建反馈测试记录。
     *
     * @return 反馈记录
     */
    private FeedbackRecord feedback() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new FeedbackRecord(
                21L,
                81L,
                44L,
                3L,
                7L,
                "a".repeat(64),
                "DISLIKE",
                "INACCURATE",
                "答案不准确",
                "RESOLVED",
                "已修正知识内容",
                "COMPLETED",
                "复测通过",
                7L,
                now,
                now.minusHours(1),
                now);
    }

    /**
     * 创建评测运行测试记录。
     *
     * @return 评测运行
     */
    private EvaluationRunRecord evaluationRun() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new EvaluationRunRecord(
                31L,
                4L,
                2L,
                3L,
                91L,
                5L,
                "LLM",
                11L,
                objectMapper.createObjectNode().put("prompt", "评分"),
                "PENDING",
                2,
                0,
                0,
                null,
                0,
                null,
                7L,
                null,
                null,
                null,
                now,
                now);
    }

    /**
     * 创建评测样本测试记录。
     *
     * @return 评测样本
     */
    private SampleRecord evaluationSample() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new SampleRecord(
                51L,
                4L,
                "如何退款？",
                "在订单页申请退款",
                objectMapper.createObjectNode(),
                objectMapper.createArrayNode().add("退款"),
                21L,
                true,
                now,
                now);
    }

    /**
     * 创建质量任务测试记录。
     *
     * @return 质量任务
     */
    private QualityTaskRecord qualityTask() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new QualityTaskRecord(
                41L,
                "修正退款回答",
                3L,
                null,
                "FEEDBACK",
                21L,
                "知识过期",
                "更新知识并复测",
                BigDecimal.ZERO,
                null,
                null,
                9L,
                "HIGH",
                LocalDate.parse("2026-08-30"),
                "PENDING",
                null,
                7L,
                null,
                now,
                now);
    }
}
