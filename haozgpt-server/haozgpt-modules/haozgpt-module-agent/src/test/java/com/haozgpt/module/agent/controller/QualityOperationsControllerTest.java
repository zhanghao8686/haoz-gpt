package com.haozgpt.module.agent.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.repository.AnalyticsRepository.AnalyticsOverview;
import com.haozgpt.module.agent.repository.EvaluationRepository.DatasetRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationResultRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationRunRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository.SampleRecord;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackPage;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackRecord;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskPage;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskRecord;
import com.haozgpt.module.agent.service.AnalyticsService;
import com.haozgpt.module.agent.service.EvaluationService;
import com.haozgpt.module.agent.service.FeedbackService;
import com.haozgpt.module.agent.service.QualityTaskService;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class QualityOperationsControllerTest {

    @Mock
    private AnalyticsService analyticsService;

    @Mock
    private FeedbackService feedbackService;

    @Mock
    private EvaluationService evaluationService;

    @Mock
    private QualityTaskService qualityTaskService;

    private MockMvc mockMvc;

    /**
     * 创建统计和反馈管理接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new AnalyticsController(analyticsService),
                        new FeedbackController(feedbackService),
                        new EvaluationController(evaluationService),
                        new QualityTaskController(qualityTaskService))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证统计总览透传全部筛选条件。
     */
    @Test
    void returnsQuestionAnswerOverviewWithFilters() throws Exception {
        AnalyticsService.AnalyticsOverviewQuery query =
                new AnalyticsService.AnalyticsOverviewQuery(
                        OffsetDateTime.parse("2026-08-20T00:00:00Z"),
                        OffsetDateTime.parse("2026-08-21T00:00:00Z"),
                        3L,
                        7L,
                        11L,
                        "a".repeat(64));
        when(analyticsService.overview(query))
                .thenReturn(new AnalyticsOverview(
                        2, 5, 8, 6, 4, 2, 9, 350, 3, 1, 1));

        mockMvc.perform(get("/api/admin/v1/analytics/overview")
                        .queryParam("createdFrom", "2026-08-20T00:00:00Z")
                        .queryParam("createdTo", "2026-08-21T00:00:00Z")
                        .queryParam("agentId", "3")
                        .queryParam("channelId", "7")
                        .queryParam("knowledgeBaseId", "11")
                        .queryParam("subjectKeyHash", "a".repeat(64)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.questionCount").value(8))
                .andExpect(jsonPath("$.failedRunCount").value(1));

        verify(analyticsService).overview(query);
    }

    /**
     * 验证管理端可以分页查询并处理反馈。
     */
    @Test
    void listsAndHandlesFeedback() throws Exception {
        FeedbackRecord feedback = feedback();
        FeedbackService.FeedbackManagementQuery query =
                new FeedbackService.FeedbackManagementQuery(
                        2,
                        20,
                        null,
                        null,
                        3L,
                        7L,
                        "a".repeat(64),
                        "DISLIKE",
                        "PENDING",
                        "PENDING");
        when(feedbackService.list(query))
                .thenReturn(new FeedbackPage(List.of(feedback), 1));
        FeedbackService.FeedbackHandlingCommand command =
                new FeedbackService.FeedbackHandlingCommand(
                        21L,
                        "RESOLVED",
                        "已处理",
                        "COMPLETED",
                        "已复测");
        when(feedbackService.handle(command)).thenReturn(feedback);

        mockMvc.perform(get("/api/admin/v1/quality/feedback")
                        .queryParam("page", "2")
                        .queryParam("size", "20")
                        .queryParam("agentId", "3")
                        .queryParam("channelId", "7")
                        .queryParam("subjectKeyHash", "a".repeat(64))
                        .queryParam("feedbackType", "DISLIKE")
                        .queryParam("handlingStatus", "PENDING")
                        .queryParam("optimizationStatus", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(21))
                .andExpect(jsonPath("$.total").value(1));
        mockMvc.perform(put("/api/admin/v1/quality/feedback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "id":21,
                                  "handlingStatus":"RESOLVED",
                                  "handlingNote":"已处理",
                                  "optimizationStatus":"COMPLETED",
                                  "optimizationNote":"已复测"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.handledByUserId").value(7));

        verify(feedbackService).list(query);
        verify(feedbackService).handle(command);
    }

    /**
     * 验证管理端可以创建数据集并维护样本和评测运行。
     */
    @Test
    void exposesEvaluationDatasetSampleAndRunEndpoints() throws Exception {
        var objectMapper = new tools.jackson.databind.ObjectMapper();
        DatasetRecord dataset = dataset();
        SampleRecord sample = sample();
        EvaluationRunRecord run = evaluationRun();
        EvaluationResultRecord result = evaluationResult();
        when(evaluationService.datasets()).thenReturn(List.of(dataset));
        when(evaluationService.samples(4L)).thenReturn(List.of(sample));
        when(evaluationService.addSample(
                        4L,
                        new EvaluationService.SampleCommand(
                                "如何退款？",
                                "在订单页申请退款",
                                objectMapper.createObjectNode(),
                                objectMapper.createArrayNode().add("退款"),
                                null,
                                true)))
                .thenReturn(sample);
        when(evaluationService.updateSample(
                        4L,
                        51L,
                        new EvaluationService.SampleCommand(
                                "如何申请退款？",
                                "在订单页申请退款",
                                objectMapper.createObjectNode(),
                                objectMapper.createArrayNode().add("退款"),
                                null,
                                true)))
                .thenReturn(sample);
        when(evaluationService.start(
                        new EvaluationService.EvaluationRunCommand(
                                4L,
                                3L,
                                5L,
                                "RULE",
                                null,
                                objectMapper.createObjectNode())))
                .thenReturn(run);
        when(evaluationService.run(31L)).thenReturn(run);
        when(evaluationService.results(31L)).thenReturn(List.of(result));
        when(evaluationService.cancel(31L)).thenReturn(run);
        when(evaluationService.scoreHuman(
                        61L,
                        new BigDecimal("0.80")))
                .thenReturn(result);

        mockMvc.perform(get("/api/admin/v1/quality/evaluation-datasets"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(4));
        mockMvc.perform(get(
                                "/api/admin/v1/quality/evaluation-datasets/4/samples"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(51));
        mockMvc.perform(post(
                                "/api/admin/v1/quality/evaluation-datasets/4/samples")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "question":"如何退款？",
                                  "expectedAnswer":"在订单页申请退款",
                                  "knowledgeScope":{},
                                  "tags":["退款"],
                                  "enabled":true
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(51));
        mockMvc.perform(put(
                                "/api/admin/v1/quality/evaluation-datasets/4/samples/51")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "question":"如何申请退款？",
                                  "expectedAnswer":"在订单页申请退款",
                                  "knowledgeScope":{},
                                  "tags":["退款"],
                                  "enabled":true
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(51));
        mockMvc.perform(delete(
                                "/api/admin/v1/quality/evaluation-datasets/4/samples/51"))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/admin/v1/quality/evaluation-runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "datasetId":4,
                                  "agentId":3,
                                  "publicationVersion":5,
                                  "evaluationType":"RULE",
                                  "evaluationConfig":{}
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(31));
        mockMvc.perform(get("/api/admin/v1/quality/evaluation-runs/31"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetVersion").value(2));
        mockMvc.perform(get(
                                "/api/admin/v1/quality/evaluation-runs/31/results"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(61));
        mockMvc.perform(post(
                                "/api/admin/v1/quality/evaluation-runs/31/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(31));
        mockMvc.perform(put(
                                "/api/admin/v1/quality/evaluation-results/61/human-score")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {"humanScore":0.80}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(61));

        verify(evaluationService).deleteSample(4L, 51L);
    }

    /**
     * 验证管理端可以维护质量任务。
     */
    @Test
    void exposesQualityTaskEndpoints() throws Exception {
        QualityTaskRecord task = qualityTask();
        QualityTaskService.QualityTaskQuery query =
                new QualityTaskService.QualityTaskQuery(
                        2,
                        20,
                        3L,
                        "PENDING",
                        "HIGH",
                        9L);
        when(qualityTaskService.list(query))
                .thenReturn(new QualityTaskPage(List.of(task), 1));
        when(qualityTaskService.task(41L)).thenReturn(task);
        when(qualityTaskService.create(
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
                                null)))
                .thenReturn(task);
        when(qualityTaskService.update(
                        41L,
                        new QualityTaskService.QualityTaskUpdateCommand(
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
                .thenReturn(task);

        mockMvc.perform(get("/api/admin/v1/quality/tasks")
                        .queryParam("page", "2")
                        .queryParam("size", "20")
                        .queryParam("agentId", "3")
                        .queryParam("status", "PENDING")
                        .queryParam("priority", "HIGH")
                        .queryParam("assigneeUserId", "9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(41));
        mockMvc.perform(get("/api/admin/v1/quality/tasks/41"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(41));
        mockMvc.perform(post("/api/admin/v1/quality/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "title":"修正退款回答",
                                  "sourceType":"FEEDBACK",
                                  "sourceId":21,
                                  "rootCause":"知识过期",
                                  "handlingSuggestion":"更新知识并复测",
                                  "assigneeUserId":9,
                                  "priority":"HIGH",
                                  "dueDate":"2026-08-30",
                                  "status":"PENDING"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(41));
        mockMvc.perform(put("/api/admin/v1/quality/tasks/41")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "title":"修正退款回答",
                                  "rootCause":"知识过期",
                                  "handlingSuggestion":"更新知识并复测",
                                  "baselineScore":0,
                                  "retestScore":0.80,
                                  "retestEvaluationResultId":61,
                                  "assigneeUserId":9,
                                  "priority":"HIGH",
                                  "dueDate":"2026-08-30",
                                  "status":"COMPLETED",
                                  "acceptanceRecord":"复测通过"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(41));

        verify(qualityTaskService).list(query);
    }

    /**
     * 验证管理端可以创建数据集、质量任务并从反馈发起转换。
     */
    @Test
    void exposesEvaluationQualityAndFeedbackConversionEndpoints()
            throws Exception {
        DatasetRecord dataset = dataset();
        SampleRecord sample = sample();
        QualityTaskRecord task = qualityTask();
        when(evaluationService.createDataset(
                        new EvaluationService.DatasetCommand(
                                "退款评测",
                                "回归退款回答",
                                "ACTIVE")))
                .thenReturn(dataset);
        when(feedbackService.convertToSample(
                        21L,
                        new FeedbackService.FeedbackSampleConversionCommand(
                                4L,
                                "在订单页申请退款",
                                new tools.jackson.databind.ObjectMapper()
                                        .createObjectNode(),
                                new tools.jackson.databind.ObjectMapper()
                                        .createArrayNode()
                                        .add("退款"))))
                .thenReturn(sample);
        when(feedbackService.convertToQualityTask(
                        21L,
                        new FeedbackService.FeedbackQualityTaskConversionCommand(
                                "修正退款回答",
                                null,
                                "知识过期",
                                "更新知识并复测",
                                9L,
                                "HIGH",
                                LocalDate.parse("2026-08-30"),
                                "PENDING",
                                null)))
                .thenReturn(task);
        when(qualityTaskService.create(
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
                                null)))
                .thenReturn(task);

        mockMvc.perform(post("/api/admin/v1/quality/evaluation-datasets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "name":"退款评测",
                                  "description":"回归退款回答",
                                  "status":"ACTIVE"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(4));
        mockMvc.perform(post(
                                "/api/admin/v1/quality/feedback/21/evaluation-samples")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "datasetId":4,
                                  "expectedAnswer":"在订单页申请退款",
                                  "knowledgeScope":{},
                                  "tags":["退款"]
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sourceFeedbackId").value(21));
        mockMvc.perform(post(
                                "/api/admin/v1/quality/feedback/21/quality-tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "title":"修正退款回答",
                                  "rootCause":"知识过期",
                                  "handlingSuggestion":"更新知识并复测",
                                  "assigneeUserId":9,
                                  "priority":"HIGH",
                                  "dueDate":"2026-08-30",
                                  "status":"PENDING"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sourceId").value(21));
        mockMvc.perform(post("/api/admin/v1/quality/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "title":"修正退款回答",
                                  "sourceType":"FEEDBACK",
                                  "sourceId":21,
                                  "rootCause":"知识过期",
                                  "handlingSuggestion":"更新知识并复测",
                                  "assigneeUserId":9,
                                  "priority":"HIGH",
                                  "dueDate":"2026-08-30",
                                  "status":"PENDING"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sourceType").value("FEEDBACK"));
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
                "已处理",
                "COMPLETED",
                "已复测",
                7L,
                now,
                now.minusHours(1),
                now);
    }

    /**
     * 创建数据集测试记录。
     *
     * @return 数据集
     */
    private DatasetRecord dataset() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new DatasetRecord(
                4L,
                "退款评测",
                "回归退款回答",
                1L,
                "ACTIVE",
                7L,
                now,
                now);
    }

    /**
     * 创建评测样本测试记录。
     *
     * @return 样本
     */
    private SampleRecord sample() {
        var objectMapper = new tools.jackson.databind.ObjectMapper();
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
     * 创建评测运行测试记录。
     *
     * @return 评测运行
     */
    private EvaluationRunRecord evaluationRun() {
        var objectMapper = new tools.jackson.databind.ObjectMapper();
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new EvaluationRunRecord(
                31L,
                4L,
                2L,
                3L,
                91L,
                5L,
                "RULE",
                null,
                objectMapper.createObjectNode(),
                "PENDING",
                1,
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
     * 创建评测结果测试记录。
     *
     * @return 评测结果
     */
    private EvaluationResultRecord evaluationResult() {
        var objectMapper = new tools.jackson.databind.ObjectMapper();
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new EvaluationResultRecord(
                61L,
                31L,
                51L,
                objectMapper.createObjectNode()
                        .put("question", "如何退款？"),
                "SUCCEEDED",
                "在订单页申请退款",
                71L,
                BigDecimal.ONE,
                null,
                new BigDecimal("0.80"),
                new BigDecimal("0.80"),
                objectMapper.createObjectNode(),
                7L,
                now,
                null,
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
