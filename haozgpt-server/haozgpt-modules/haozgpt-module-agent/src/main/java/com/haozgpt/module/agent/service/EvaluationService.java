package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.EvaluationRepository;
import com.haozgpt.module.agent.repository.EvaluationRepository.DatasetRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationResultRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationRunRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository.SampleRecord;
import com.haozgpt.module.agent.repository.PublicationRepository;
import com.haozgpt.module.agent.repository.PublicationRepository.PublicationRecord;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class EvaluationService {

    private static final Set<String> DATASET_STATUSES =
            Set.of("DRAFT", "ACTIVE", "ARCHIVED");
    private static final Set<String> EVALUATION_TYPES =
            Set.of("RULE", "LLM", "HUMAN");

    private final EvaluationRepository repository;
    private final PublicationRepository publicationRepository;
    private final AgentRunService agentRunService;
    private final CurrentAdministratorApi currentAdministratorApi;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 创建评测业务服务。
     *
     * @param repository 评测仓储
     * @param publicationRepository 发布仓储
     * @param agentRunService Agent 运行服务
     * @param currentAdministratorApi 当前管理员接口
     */
    public EvaluationService(
            EvaluationRepository repository,
            PublicationRepository publicationRepository,
            AgentRunService agentRunService,
            CurrentAdministratorApi currentAdministratorApi) {
        this.repository = repository;
        this.publicationRepository = publicationRepository;
        this.agentRunService = agentRunService;
        this.currentAdministratorApi = currentAdministratorApi;
    }

    /**
     * 创建评测数据集。
     *
     * @param command 数据集命令
     * @return 新数据集
     */
    public DatasetRecord createDataset(DatasetCommand command) {
        String name = requiredText(command.name(), 100, "数据集名称");
        String status = requiredEnum(
                command.status(),
                DATASET_STATUSES,
                "数据集状态");
        return repository.createDataset(
                name,
                optionalText(command.description(), 1000, "数据集说明"),
                status,
                currentAdministratorApi.currentAdministratorId());
    }

    /**
     * 查询全部评测数据集。
     *
     * @return 数据集列表
     */
    public List<DatasetRecord> datasets() {
        return repository.findDatasets();
    }

    /**
     * 查询数据集当前样本。
     *
     * @param datasetId 数据集主键
     * @return 样本列表
     */
    public List<SampleRecord> samples(long datasetId) {
        requireDataset(datasetId);
        return repository.findSamples(datasetId);
    }

    /**
     * 新增评测样本。
     *
     * @param datasetId 数据集主键
     * @param command 样本命令
     * @return 新样本
     */
    public SampleRecord addSample(
            long datasetId,
            SampleCommand command) {
        validateSample(command);
        return repository.addSample(
                datasetId,
                command.question().trim(),
                optionalText(
                        command.expectedAnswer(),
                        20000,
                        "期望答案"),
                object(command.knowledgeScope(), "知识范围"),
                array(command.tags(), "样本标签"),
                command.sourceFeedbackId());
    }

    /**
     * 将消息反馈转换为可追溯评测样本。
     *
     * @param feedbackId 反馈主键
     * @param datasetId 数据集主键
     * @param command 转换命令
     * @return 新样本
     */
    @Transactional
    public SampleRecord addSampleFromFeedback(
            long feedbackId,
            long datasetId,
            FeedbackSampleCommand command) {
        var source = repository.findFeedbackSampleSource(feedbackId)
                .orElseThrow(() -> notFound("反馈不存在"));
        if (source.question() == null || source.question().isBlank()) {
            throw invalid("反馈前没有可用于评测的用户问题");
        }
        return addSample(
                datasetId,
                new SampleCommand(
                        source.question(),
                        command.expectedAnswer(),
                        command.knowledgeScope(),
                        command.tags(),
                        feedbackId,
                        true));
    }

    /**
     * 修改评测样本。
     *
     * @param datasetId 数据集主键
     * @param sampleId 样本主键
     * @param command 样本命令
     * @return 更新后的样本
     */
    public SampleRecord updateSample(
            long datasetId,
            long sampleId,
            SampleCommand command) {
        validateSample(command);
        return repository.updateSample(
                        datasetId,
                        sampleId,
                        command.question().trim(),
                        optionalText(
                                command.expectedAnswer(),
                                20000,
                                "期望答案"),
                        object(command.knowledgeScope(), "知识范围"),
                        array(command.tags(), "样本标签"),
                        command.enabled())
                .orElseThrow(() -> notFound("评测样本不存在"));
    }

    /**
     * 删除当前数据集样本。
     *
     * @param datasetId 数据集主键
     * @param sampleId 样本主键
     */
    public void deleteSample(long datasetId, long sampleId) {
        if (!repository.deleteSample(datasetId, sampleId)) {
            throw notFound("评测样本不存在");
        }
    }

    /**
     * 固定发布版本和数据集版本并启动评测。
     *
     * @param command 启动命令
     * @return 新评测运行
     */
    @Transactional
    public EvaluationRunRecord start(EvaluationRunCommand command) {
        String evaluationType = requiredEnum(
                command.evaluationType(),
                EVALUATION_TYPES,
                "评测方式");
        if ("LLM".equals(evaluationType)
                != (command.evaluatorModelConfigId() != null)) {
            throw invalid("LLM 评测必须且只能配置评测模型");
        }
        JsonNode evaluationConfig = object(
                command.evaluationConfig(),
                "评测配置");
        PublicationRecord publication = publicationRepository.findPublication(
                        command.agentId(),
                        command.publicationVersion())
                .orElseThrow(() -> notFound("Agent 发布版本不存在"));
        return repository.createRun(
                command.datasetId(),
                command.agentId(),
                publication.id(),
                evaluationType,
                command.evaluatorModelConfigId(),
                evaluationConfig,
                currentAdministratorApi.currentAdministratorId());
    }

    /**
     * 查询评测运行。
     *
     * @param runId 评测运行主键
     * @return 评测运行
     */
    public EvaluationRunRecord run(long runId) {
        return repository.findRun(runId)
                .orElseThrow(() -> notFound("评测运行不存在"));
    }

    /**
     * 查询评测逐样本结果。
     *
     * @param runId 评测运行主键
     * @return 评测结果
     */
    public List<EvaluationResultRecord> results(long runId) {
        run(runId);
        return repository.findResults(runId);
    }

    /**
     * 请求取消评测及其当前活跃 Agent 运行。
     *
     * @param runId 评测运行主键
     * @return 取消后的评测运行
     */
    @Transactional
    public EvaluationRunRecord cancel(long runId) {
        long administratorId =
                currentAdministratorApi.currentAdministratorId();
        boolean accepted = repository.requestCancellation(
                runId,
                administratorId);
        if (!accepted) {
            throw stateConflict("评测运行当前不可取消");
        }
        List<Long> activeAgentRunIds =
                repository.findActiveAgentRunIds(runId);
        activeAgentRunIds.forEach(agentRunId ->
                agentRunService.requestAdministrativeCancellation(
                        agentRunId,
                        administratorId,
                        "管理员取消评测运行"));
        return run(runId);
    }

    /**
     * 保存人工评测分数。
     *
     * @param resultId 评测结果主键
     * @param humanScore 人工评分
     * @return 更新后的评测结果
     */
    public EvaluationResultRecord scoreHuman(
            long resultId,
            BigDecimal humanScore) {
        if (humanScore == null) {
            throw invalid("人工评分不能为空");
        }
        return repository.scoreHuman(
                        resultId,
                        currentAdministratorApi.currentAdministratorId(),
                        humanScore)
                .orElseThrow(() -> notFound("评测结果不存在"));
    }

    /**
     * 校验样本命令。
     *
     * @param command 样本命令
     */
    private void validateSample(SampleCommand command) {
        requiredText(command.question(), 20000, "评测问题");
        object(command.knowledgeScope(), "知识范围");
        array(command.tags(), "样本标签");
    }

    /**
     * 查询并确认数据集存在。
     *
     * @param datasetId 数据集主键
     * @return 数据集
     */
    private DatasetRecord requireDataset(long datasetId) {
        return repository.findDataset(datasetId)
                .orElseThrow(() -> notFound("评测数据集不存在"));
    }

    /**
     * 校验必填枚举值。
     *
     * @param value 输入值
     * @param allowed 允许值
     * @param fieldName 字段名称
     * @return 规范化值
     */
    private String requiredEnum(
            String value,
            Set<String> allowed,
            String fieldName) {
        String normalized = value == null ? null : value.trim();
        if (!allowed.contains(normalized)) {
            throw invalid(fieldName + "无效");
        }
        return normalized;
    }

    /**
     * 校验必填文本。
     *
     * @param value 输入值
     * @param maxLength 最大长度
     * @param fieldName 字段名称
     * @return 规范化值
     */
    private String requiredText(
            String value,
            int maxLength,
            String fieldName) {
        String normalized = optionalText(value, maxLength, fieldName);
        if (normalized == null) {
            throw invalid(fieldName + "不能为空");
        }
        return normalized;
    }

    /**
     * 校验可选文本。
     *
     * @param value 输入值
     * @param maxLength 最大长度
     * @param fieldName 字段名称
     * @return 规范化值或空值
     */
    private String optionalText(
            String value,
            int maxLength,
            String fieldName) {
        String normalized =
                value == null || value.isBlank() ? null : value.trim();
        if (normalized != null && normalized.length() > maxLength) {
            throw invalid(fieldName + "长度超过限制");
        }
        return normalized;
    }

    /**
     * 读取 JSON 对象，空值使用空对象。
     *
     * @param value 输入 JSON
     * @param fieldName 字段名称
     * @return JSON 对象
     */
    private JsonNode object(JsonNode value, String fieldName) {
        JsonNode normalized = value == null
                ? objectMapper.createObjectNode()
                : value;
        if (!normalized.isObject()) {
            throw invalid(fieldName + "必须为 JSON 对象");
        }
        return normalized;
    }

    /**
     * 读取 JSON 数组，空值使用空数组。
     *
     * @param value 输入 JSON
     * @param fieldName 字段名称
     * @return JSON 数组
     */
    private JsonNode array(JsonNode value, String fieldName) {
        JsonNode normalized = value == null
                ? objectMapper.createArrayNode()
                : value;
        if (!normalized.isArray()) {
            throw invalid(fieldName + "必须为 JSON 数组");
        }
        return normalized;
    }

    /**
     * 创建评测参数错误。
     *
     * @param detail 错误说明
     * @return 参数异常
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "evaluation-command-invalid",
                "评测参数无效",
                detail);
    }

    /**
     * 创建评测资源不存在错误。
     *
     * @param detail 错误说明
     * @return 不存在异常
     */
    private HaozGptProblemException notFound(String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "evaluation-not-found",
                "评测资源不存在",
                detail);
    }

    /**
     * 创建评测状态冲突错误。
     *
     * @param detail 错误说明
     * @return 状态冲突异常
     */
    private HaozGptProblemException stateConflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "evaluation-state-conflict",
                "评测状态冲突",
                detail);
    }

    public record DatasetCommand(
            String name,
            String description,
            String status) {
    }

    public record SampleCommand(
            String question,
            String expectedAnswer,
            JsonNode knowledgeScope,
            JsonNode tags,
            Long sourceFeedbackId,
            boolean enabled) {
    }

    public record FeedbackSampleCommand(
            String expectedAnswer,
            JsonNode knowledgeScope,
            JsonNode tags) {
    }

    public record EvaluationRunCommand(
            long datasetId,
            long agentId,
            long publicationVersion,
            String evaluationType,
            Long evaluatorModelConfigId,
            JsonNode evaluationConfig) {
    }
}
