package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.QualityTaskRepository;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskCreate;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskPage;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskPageQuery;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskRecord;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskSource;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskUpdate;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QualityTaskService {

    private static final Set<String> SOURCE_TYPES =
            Set.of("FEEDBACK", "EVALUATION_RESULT", "AGENT_RUN", "MANUAL");
    private static final Set<String> PRIORITIES =
            Set.of("LOW", "MEDIUM", "HIGH", "URGENT");
    private static final Set<String> STATUSES = Set.of(
            "PENDING",
            "IN_PROGRESS",
            "WAITING_RETEST",
            "COMPLETED",
            "CLOSED");

    private final QualityTaskRepository repository;
    private final CurrentAdministratorApi currentAdministratorApi;

    /**
     * 创建质量任务业务服务。
     *
     * @param repository 质量任务仓储
     * @param currentAdministratorApi 当前管理员接口
     */
    public QualityTaskService(
            QualityTaskRepository repository,
            CurrentAdministratorApi currentAdministratorApi) {
        this.repository = repository;
        this.currentAdministratorApi = currentAdministratorApi;
    }

    /**
     * 创建人工或可追溯来源的质量任务。
     *
     * @param command 创建命令
     * @return 新质量任务
     */
    @Transactional
    public QualityTaskRecord create(QualityTaskCreateCommand command) {
        String sourceType = requiredEnum(
                command.sourceType(),
                SOURCE_TYPES,
                "质量任务来源");
        String priority = requiredEnum(
                command.priority(),
                PRIORITIES,
                "质量任务优先级");
        String status = requiredEnum(
                command.status(),
                STATUSES,
                "质量任务状态");
        QualityTaskSource source = resolveSource(
                sourceType,
                command.sourceId(),
                command.agentId());
        String title = normalized(command.title());
        if (title == null) {
            title = sourceTitle(source.question());
        }
        BigDecimal baselineScore = source.baselineScore() == null
                ? command.baselineScore()
                : source.baselineScore();
        String handlingSuggestion =
                normalized(command.handlingSuggestion());
        String acceptanceRecord =
                normalized(command.acceptanceRecord());
        validateCompletion(
                status,
                acceptanceRecord,
                handlingSuggestion,
                baselineScore,
                null);
        return repository.createTask(new QualityTaskCreate(
                requiredText(title, 200, "质量任务标题"),
                source.agentId(),
                command.knowledgeBaseId() == null
                        ? source.knowledgeBaseId()
                        : command.knowledgeBaseId(),
                sourceType,
                command.sourceId(),
                normalized(command.rootCause()),
                handlingSuggestion,
                baselineScore,
                command.assigneeUserId(),
                priority,
                command.dueDate(),
                status,
                acceptanceRecord,
                currentAdministratorApi.currentAdministratorId()));
    }

    /**
     * 更新质量任务处理、复测和验收内容。
     *
     * @param taskId 质量任务主键
     * @param command 更新命令
     * @return 更新后的任务
     */
    @Transactional
    public QualityTaskRecord update(
            long taskId,
            QualityTaskUpdateCommand command) {
        QualityTaskRecord current = requireTask(taskId);
        String priority = requiredEnum(
                command.priority(),
                PRIORITIES,
                "质量任务优先级");
        String status = requiredEnum(
                command.status(),
                STATUSES,
                "质量任务状态");
        BigDecimal baselineScore = command.baselineScore() == null
                ? current.baselineScore()
                : command.baselineScore();
        BigDecimal retestScore = command.retestScore() == null
                ? current.retestScore()
                : command.retestScore();
        Long retestEvaluationResultId =
                command.retestEvaluationResultId() == null
                        ? current.retestEvaluationResultId()
                        : command.retestEvaluationResultId();
        if (retestEvaluationResultId != null) {
            QualityTaskSource retest = repository.findSource(
                            "EVALUATION_RESULT",
                            retestEvaluationResultId)
                    .orElseThrow(() -> invalid("复测评测结果不存在"));
            if (retest.agentId() != current.agentId()) {
                throw invalid("复测评测结果不属于当前任务 Agent");
            }
            if (!"SUCCEEDED".equals(retest.status())
                    || retest.baselineScore() == null) {
                throw invalid("复测评测结果尚未成功完成");
            }
            if (command.retestScore() != null
                    && command.retestScore()
                            .compareTo(retest.baselineScore()) != 0) {
                throw invalid("复测分必须与评测结果最终分一致");
            }
            retestScore = retest.baselineScore();
        }
        String rootCause = normalized(command.rootCause());
        String handlingSuggestion =
                normalized(command.handlingSuggestion());
        if (handlingSuggestion == null) {
            handlingSuggestion = current.handlingSuggestion();
        }
        String acceptanceRecord =
                normalized(command.acceptanceRecord());
        validateCompletion(
                status,
                acceptanceRecord,
                handlingSuggestion,
                baselineScore,
                retestScore);
        return repository.updateTask(
                        taskId,
                        new QualityTaskUpdate(
                                requiredText(
                                        command.title(),
                                        200,
                                        "质量任务标题"),
                                command.knowledgeBaseId(),
                                rootCause,
                                handlingSuggestion,
                                baselineScore,
                                retestScore,
                                retestEvaluationResultId,
                                command.assigneeUserId(),
                                priority,
                                command.dueDate(),
                                status,
                                acceptanceRecord))
                .orElseThrow(() -> notFound("质量任务不存在"));
    }

    /**
     * 查询质量任务详情。
     *
     * @param taskId 质量任务主键
     * @return 质量任务
     */
    public QualityTaskRecord task(long taskId) {
        return requireTask(taskId);
    }

    /**
     * 分页查询质量任务。
     *
     * @param query 管理查询
     * @return 质量任务分页
     */
    public QualityTaskPage list(QualityTaskQuery query) {
        if (query.page() < 1 || query.size() < 1 || query.size() > 100) {
            throw invalid("质量任务分页参数无效");
        }
        validateOptional(query.status(), STATUSES, "质量任务状态");
        validateOptional(query.priority(), PRIORITIES, "质量任务优先级");
        return repository.findPage(new QualityTaskPageQuery(
                query.page(),
                query.size(),
                query.agentId(),
                normalized(query.status()),
                normalized(query.priority()),
                query.assigneeUserId()));
    }

    /**
     * 解析任务来源并校验 Agent 归属。
     *
     * @param sourceType 来源类型
     * @param sourceId 来源主键
     * @param requestedAgentId 请求中的 Agent
     * @return 可信来源
     */
    private QualityTaskSource resolveSource(
            String sourceType,
            Long sourceId,
            Long requestedAgentId) {
        if ("MANUAL".equals(sourceType)) {
            if (sourceId != null || requestedAgentId == null) {
                throw invalid("人工任务必须指定 Agent 且不能指定来源主键");
            }
            return new QualityTaskSource(
                    requestedAgentId,
                    null,
                    null,
                    null,
                    null);
        }
        if (sourceId == null) {
            throw invalid("非人工任务必须指定来源主键");
        }
        QualityTaskSource source = repository.findSource(sourceType, sourceId)
                .orElseThrow(() -> invalid("质量任务来源不存在"));
        if (requestedAgentId != null
                && requestedAgentId.longValue() != source.agentId()) {
            throw invalid("质量任务来源不属于指定 Agent");
        }
        return source;
    }

    /**
     * 校验完成态验收和评分口径。
     *
     * @param status 任务状态
     * @param acceptanceRecord 验收记录
     * @param handlingSuggestion 处理记录
     * @param baselineScore 基线分
     * @param retestScore 复测分
     */
    private void validateCompletion(
            String status,
            String acceptanceRecord,
            String handlingSuggestion,
            BigDecimal baselineScore,
            BigDecimal retestScore) {
        if (!"COMPLETED".equals(status)) {
            return;
        }
        if (acceptanceRecord == null) {
            throw invalid("完成质量任务前必须填写验收记录");
        }
        if (handlingSuggestion == null) {
            throw invalid("完成质量任务前必须保留处理记录");
        }
        if ((baselineScore == null) != (retestScore == null)) {
            throw invalid("存在评分口径时必须同时填写基线分和复测分");
        }
    }

    /**
     * 将来源问题转换为不超过字段长度的任务标题。
     *
     * @param question 来源问题
     * @return 任务标题
     */
    private String sourceTitle(String question) {
        String normalized = normalized(question);
        if (normalized == null || normalized.length() <= 200) {
            return normalized;
        }
        return normalized.substring(0, 200);
    }

    /**
     * 查询并确认质量任务存在。
     *
     * @param taskId 质量任务主键
     * @return 质量任务
     */
    private QualityTaskRecord requireTask(long taskId) {
        return repository.findById(taskId)
                .orElseThrow(() -> notFound("质量任务不存在"));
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
        String normalized = normalized(value);
        if (!allowed.contains(normalized)) {
            throw invalid(fieldName + "无效");
        }
        return normalized;
    }

    /**
     * 校验可选枚举值。
     *
     * @param value 输入值
     * @param allowed 允许值
     * @param fieldName 字段名称
     */
    private void validateOptional(
            String value,
            Set<String> allowed,
            String fieldName) {
        String normalized = normalized(value);
        if (normalized != null && !allowed.contains(normalized)) {
            throw invalid(fieldName + "无效");
        }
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
        String normalized = normalized(value);
        if (normalized == null) {
            throw invalid(fieldName + "不能为空");
        }
        if (normalized.length() > maxLength) {
            throw invalid(fieldName + "长度超过限制");
        }
        return normalized;
    }

    /**
     * 规范化可选文本。
     *
     * @param value 输入值
     * @return 去除首尾空白后的文本或空值
     */
    private String normalized(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 创建质量任务参数错误。
     *
     * @param detail 错误说明
     * @return 参数异常
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "quality-task-command-invalid",
                "质量任务参数无效",
                detail);
    }

    /**
     * 创建质量任务不存在错误。
     *
     * @param detail 错误说明
     * @return 不存在异常
     */
    private HaozGptProblemException notFound(String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "quality-task-not-found",
                "质量任务不存在",
                detail);
    }

    public record QualityTaskCreateCommand(
            String title,
            Long agentId,
            Long knowledgeBaseId,
            String sourceType,
            Long sourceId,
            String rootCause,
            String handlingSuggestion,
            BigDecimal baselineScore,
            Long assigneeUserId,
            String priority,
            LocalDate dueDate,
            String status,
            String acceptanceRecord) {
    }

    public record QualityTaskUpdateCommand(
            String title,
            Long knowledgeBaseId,
            String rootCause,
            String handlingSuggestion,
            BigDecimal baselineScore,
            BigDecimal retestScore,
            Long retestEvaluationResultId,
            Long assigneeUserId,
            String priority,
            LocalDate dueDate,
            String status,
            String acceptanceRecord) {
    }

    public record QualityTaskQuery(
            int page,
            int size,
            Long agentId,
            String status,
            String priority,
            Long assigneeUserId) {
    }
}
