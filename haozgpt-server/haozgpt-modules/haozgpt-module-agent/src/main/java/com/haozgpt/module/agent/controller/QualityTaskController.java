package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskPage;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskRecord;
import com.haozgpt.module.agent.service.QualityTaskService;
import com.haozgpt.module.agent.service.QualityTaskService.QualityTaskCreateCommand;
import com.haozgpt.module.agent.service.QualityTaskService.QualityTaskQuery;
import com.haozgpt.module.agent.service.QualityTaskService.QualityTaskUpdateCommand;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端质量优化任务接口。
 */
@Tag(name = "质量优化任务")
@Validated
@RestController
@RequestMapping("/api/admin/v1/quality/tasks")
public class QualityTaskController {

    private final QualityTaskService service;

    /**
     * 创建质量任务管理接口。
     *
     * @param service 质量任务服务
     */
    public QualityTaskController(QualityTaskService service) {
        this.service = service;
    }

    /**
     * 分页查询质量任务。
     *
     * @param page 页码
     * @param size 每页数量
     * @param agentId Agent 主键
     * @param status 任务状态
     * @param priority 优先级
     * @param assigneeUserId 负责人主键
     * @return 质量任务分页
     */
    @Operation(summary = "分页查询质量任务")
    @GetMapping
    public QualityTaskPage list(
            @RequestParam(name = "page", defaultValue = "1") @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "agentId", required = false) Long agentId,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "priority", required = false)
            String priority,
            @RequestParam(name = "assigneeUserId", required = false)
            Long assigneeUserId) {
        return service.list(new QualityTaskQuery(
                page,
                size,
                agentId,
                status,
                priority,
                assigneeUserId));
    }

    /**
     * 查询质量任务详情。
     *
     * @param taskId 质量任务主键
     * @return 质量任务
     */
    @Operation(summary = "查询质量任务详情")
    @GetMapping("/{taskId}")
    public QualityTaskRecord get(
            @PathVariable("taskId") @Positive long taskId) {
        return service.task(taskId);
    }

    /**
     * 创建质量任务。
     *
     * @param request 创建请求
     * @return 新质量任务
     */
    @Operation(summary = "创建质量任务")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public QualityTaskRecord create(
            @Valid @RequestBody QualityTaskCreateRequest request) {
        return service.create(request.toCommand());
    }

    /**
     * 更新质量任务。
     *
     * @param taskId 质量任务主键
     * @param request 更新请求
     * @return 更新后的质量任务
     */
    @Operation(summary = "更新质量任务")
    @PutMapping("/{taskId}")
    public QualityTaskRecord update(
            @PathVariable("taskId") @Positive long taskId,
            @Valid @RequestBody QualityTaskUpdateRequest request) {
        return service.update(taskId, request.toCommand());
    }

    @Schema(name = "QualityTaskCreateRequest")
    public record QualityTaskCreateRequest(
            @NotBlank @Size(max = 200) String title,
            @Positive Long agentId,
            @Positive Long knowledgeBaseId,
            @NotBlank String sourceType,
            @Positive Long sourceId,
            String rootCause,
            String handlingSuggestion,
            BigDecimal baselineScore,
            @Positive Long assigneeUserId,
            @NotBlank String priority,
            LocalDate dueDate,
            @NotBlank String status,
            String acceptanceRecord) {

        /**
         * 转换为质量任务创建命令。
         *
         * @return 创建命令
         */
        public QualityTaskCreateCommand toCommand() {
            return new QualityTaskCreateCommand(
                    title,
                    agentId,
                    knowledgeBaseId,
                    sourceType,
                    sourceId,
                    rootCause,
                    handlingSuggestion,
                    baselineScore,
                    assigneeUserId,
                    priority,
                    dueDate,
                    status,
                    acceptanceRecord);
        }
    }

    @Schema(name = "QualityTaskUpdateRequest")
    public record QualityTaskUpdateRequest(
            @NotBlank @Size(max = 200) String title,
            @Positive Long knowledgeBaseId,
            String rootCause,
            String handlingSuggestion,
            BigDecimal baselineScore,
            BigDecimal retestScore,
            @Positive Long retestEvaluationResultId,
            @Positive Long assigneeUserId,
            @NotBlank String priority,
            LocalDate dueDate,
            @NotBlank String status,
            String acceptanceRecord) {

        /**
         * 转换为质量任务更新命令。
         *
         * @return 更新命令
         */
        public QualityTaskUpdateCommand toCommand() {
            return new QualityTaskUpdateCommand(
                    title,
                    knowledgeBaseId,
                    rootCause,
                    handlingSuggestion,
                    baselineScore,
                    retestScore,
                    retestEvaluationResultId,
                    assigneeUserId,
                    priority,
                    dueDate,
                    status,
                    acceptanceRecord);
        }
    }
}
