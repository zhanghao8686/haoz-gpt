package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.FeedbackRepository;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackHandlingUpdate;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackPage;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackPageQuery;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackRecord;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackSubmission;
import com.haozgpt.module.agent.repository.EvaluationRepository.SampleRecord;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskRecord;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
public class FeedbackService {

    private static final Set<String> FEEDBACK_TYPES =
            Set.of("LIKE", "DISLIKE");
    private static final Set<String> HANDLING_STATUSES =
            Set.of("PENDING", "PROCESSING", "RESOLVED", "CLOSED");
    private static final Set<String> OPTIMIZATION_STATUSES =
            Set.of("NOT_REQUIRED", "PENDING", "IN_PROGRESS", "COMPLETED");

    private final FeedbackRepository repository;
    private final CurrentAdministratorApi currentAdministratorApi;
    private final EvaluationService evaluationService;
    private final QualityTaskService qualityTaskService;

    /**
     * 创建反馈业务服务。
     *
     * @param repository 反馈仓储
     * @param currentAdministratorApi 当前管理员接口
     * @param evaluationService 评测服务
     * @param qualityTaskService 质量任务服务
     */
    public FeedbackService(
            FeedbackRepository repository,
            CurrentAdministratorApi currentAdministratorApi,
            EvaluationService evaluationService,
            QualityTaskService qualityTaskService) {
        this.repository = repository;
        this.currentAdministratorApi = currentAdministratorApi;
        this.evaluationService = evaluationService;
        this.qualityTaskService = qualityTaskService;
    }

    /**
     * 提交当前公开会话拥有的助手消息反馈。
     *
     * @param messageId 助手消息主键
     * @param conversationId 会话主键
     * @param channelId 渠道主键
     * @param subjectKeyHash 主体摘要
     * @param command 反馈内容
     * @return 安全反馈视图
     */
    public FeedbackView submitPublic(
            long messageId,
            long conversationId,
            long channelId,
            String subjectKeyHash,
            FeedbackCommand command) {
        FeedbackSubmission submission = submission(command);
        return repository.upsertPublicFeedback(
                        messageId,
                        conversationId,
                        channelId,
                        subjectKeyHash,
                        submission)
                .map(this::toView)
                .orElseThrow(() -> resourceNotFound(
                        "助手消息不存在或不属于当前公开会话"));
    }

    /**
     * 提交当前 API Key 拥有且在资源范围内的助手消息反馈。
     *
     * @param messageId 助手消息主键
     * @param subjectKeyHash API Key 主体摘要
     * @param allowedAgentIds 当前 API Key 的 Agent 范围
     * @param command 反馈内容
     * @return 安全反馈视图
     */
    public FeedbackView submitOpen(
            long messageId,
            String subjectKeyHash,
            Set<Long> allowedAgentIds,
            FeedbackCommand command) {
        FeedbackSubmission submission = submission(command);
        return repository.upsertOpenFeedback(
                        messageId,
                        subjectKeyHash,
                        allowedAgentIds,
                        submission)
                .map(this::toView)
                .orElseThrow(() -> resourceNotFound(
                        "助手消息不存在或不属于当前 API Key"));
    }

    /**
     * 分页查询管理端反馈。
     *
     * @param query 管理查询
     * @return 反馈分页
     */
    public FeedbackPage list(FeedbackManagementQuery query) {
        if (query == null || query.page() < 1 || query.size() < 1
                || query.size() > 100) {
            throw invalid("feedback-page-invalid", "反馈分页参数无效");
        }
        validateRange(query.createdFrom(), query.createdTo());
        validateOptional(FEEDBACK_TYPES, query.feedbackType(), "反馈类型无效");
        validateOptional(
                HANDLING_STATUSES,
                query.handlingStatus(),
                "反馈处理状态无效");
        validateOptional(
                OPTIMIZATION_STATUSES,
                query.optimizationStatus(),
                "反馈优化状态无效");
        return repository.findPage(new FeedbackPageQuery(
                query.page(),
                query.size(),
                query.createdFrom(),
                query.createdTo(),
                query.agentId(),
                query.channelId(),
                normalized(query.subjectKeyHash()),
                normalized(query.feedbackType()),
                normalized(query.handlingStatus()),
                normalized(query.optimizationStatus())));
    }

    /**
     * 保存反馈处理和质量优化状态。
     *
     * @param command 处理命令
     * @return 更新后的反馈
     */
    @Transactional
    public FeedbackRecord handle(FeedbackHandlingCommand command) {
        validateRequired(
                HANDLING_STATUSES,
                command.handlingStatus(),
                "反馈处理状态无效");
        validateRequired(
                OPTIMIZATION_STATUSES,
                command.optimizationStatus(),
                "反馈优化状态无效");
        long administratorId =
                currentAdministratorApi.currentAdministratorId();
        return repository.updateHandling(
                        command.id(),
                        administratorId,
                        new FeedbackHandlingUpdate(
                                command.handlingStatus(),
                                normalized(command.handlingNote()),
                                command.optimizationStatus(),
                                normalized(command.optimizationNote())))
                .orElseThrow(() -> resourceNotFound("反馈不存在"));
    }

    /**
     * 将反馈转换为评测样本。
     *
     * @param feedbackId 反馈主键
     * @param command 转换命令
     * @return 新评测样本
     */
    @Transactional
    public SampleRecord convertToSample(
            long feedbackId,
            FeedbackSampleConversionCommand command) {
        return evaluationService.addSampleFromFeedback(
                feedbackId,
                command.datasetId(),
                new EvaluationService.FeedbackSampleCommand(
                        command.expectedAnswer(),
                        command.knowledgeScope(),
                        command.tags()));
    }

    /**
     * 将反馈转换为质量优化任务。
     *
     * @param feedbackId 反馈主键
     * @param command 转换命令
     * @return 新质量任务
     */
    @Transactional
    public QualityTaskRecord convertToQualityTask(
            long feedbackId,
            FeedbackQualityTaskConversionCommand command) {
        return qualityTaskService.create(
                new QualityTaskService.QualityTaskCreateCommand(
                        command.title(),
                        null,
                        command.knowledgeBaseId(),
                        "FEEDBACK",
                        feedbackId,
                        command.rootCause(),
                        command.handlingSuggestion(),
                        null,
                        command.assigneeUserId(),
                        command.priority(),
                        command.dueDate(),
                        command.status(),
                        command.acceptanceRecord()));
    }

    /**
     * 校验并转换用户提交内容。
     *
     * @param command 反馈命令
     * @return 仓储提交内容
     */
    private FeedbackSubmission submission(FeedbackCommand command) {
        validateRequired(
                FEEDBACK_TYPES,
                command.feedbackType(),
                "反馈类型无效");
        String category = normalized(command.category());
        String content = normalized(command.content());
        if (category != null && category.length() > 64) {
            throw invalid("feedback-category-invalid", "反馈分类不能超过 64 个字符");
        }
        if (content != null && content.length() > 2000) {
            throw invalid("feedback-content-invalid", "反馈内容不能超过 2000 个字符");
        }
        return new FeedbackSubmission(
                command.feedbackType().trim(),
                category,
                content);
    }

    /**
     * 校验可选时间范围。
     *
     * @param createdFrom 开始时间
     * @param createdTo 结束时间
     */
    private void validateRange(
            OffsetDateTime createdFrom,
            OffsetDateTime createdTo) {
        if (createdFrom != null
                && createdTo != null
                && !createdTo.isAfter(createdFrom)) {
            throw invalid(
                    "feedback-range-invalid",
                    "反馈查询结束时间必须晚于开始时间");
        }
    }

    /**
     * 校验必填状态值。
     *
     * @param allowed 允许值
     * @param value 输入值
     * @param detail 错误说明
     */
    private void validateRequired(
            Set<String> allowed,
            String value,
            String detail) {
        if (value == null || !allowed.contains(value.trim())) {
            throw invalid("feedback-state-invalid", detail);
        }
    }

    /**
     * 校验可选状态值。
     *
     * @param allowed 允许值
     * @param value 输入值
     * @param detail 错误说明
     */
    private void validateOptional(
            Set<String> allowed,
            String value,
            String detail) {
        if (value != null
                && !value.isBlank()
                && !allowed.contains(value.trim())) {
            throw invalid("feedback-filter-invalid", detail);
        }
    }

    /**
     * 转换为不泄露主体摘要的反馈视图。
     *
     * @param record 反馈记录
     * @return 安全反馈视图
     */
    private FeedbackView toView(FeedbackRecord record) {
        return new FeedbackView(
                record.id(),
                record.messageId(),
                record.feedbackType(),
                record.category(),
                record.content(),
                record.createdAt(),
                record.updatedAt());
    }

    /**
     * 规范化可选文本。
     *
     * @param value 原始文本
     * @return 去除首尾空白后的文本或空值
     */
    private String normalized(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 创建反馈资源不存在异常。
     *
     * @param detail 错误说明
     * @return 资源不存在异常
     */
    private HaozGptProblemException resourceNotFound(String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "feedback-not-found",
                "反馈资源不存在",
                detail);
    }

    /**
     * 创建反馈参数错误。
     *
     * @param type 稳定错误类型
     * @param detail 错误说明
     * @return 参数错误
     */
    private HaozGptProblemException invalid(String type, String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                type,
                "反馈参数无效",
                detail);
    }

    public record FeedbackCommand(
            @NotBlank
            @Pattern(regexp = "LIKE|DISLIKE")
            String feedbackType,
            @Size(max = 64) String category,
            @Size(max = 2000) String content) {
    }

    public record FeedbackView(
            long id,
            long messageId,
            String feedbackType,
            String category,
            String content,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record FeedbackManagementQuery(
            @Min(1) int page,
            @Min(1) @Max(100) int size,
            OffsetDateTime createdFrom,
            OffsetDateTime createdTo,
            Long agentId,
            Long channelId,
            String subjectKeyHash,
            String feedbackType,
            String handlingStatus,
            String optimizationStatus) {
    }

    public record FeedbackHandlingCommand(
            @Positive long id,
            @NotBlank
            @Pattern(regexp = "PENDING|PROCESSING|RESOLVED|CLOSED")
            String handlingStatus,
            String handlingNote,
            @NotBlank
            @Pattern(regexp = "NOT_REQUIRED|PENDING|IN_PROGRESS|COMPLETED")
            String optimizationStatus,
            String optimizationNote) {
    }

    public record FeedbackSampleConversionCommand(
            long datasetId,
            String expectedAnswer,
            JsonNode knowledgeScope,
            JsonNode tags) {
    }

    public record FeedbackQualityTaskConversionCommand(
            String title,
            Long knowledgeBaseId,
            String rootCause,
            String handlingSuggestion,
            Long assigneeUserId,
            String priority,
            LocalDate dueDate,
            String status,
            String acceptanceRecord) {
    }
}
