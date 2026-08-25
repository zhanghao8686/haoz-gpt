package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.repository.EvaluationRepository.SampleRecord;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackPage;
import com.haozgpt.module.agent.repository.FeedbackRepository.FeedbackRecord;
import com.haozgpt.module.agent.repository.QualityTaskRepository.QualityTaskRecord;
import com.haozgpt.module.agent.service.FeedbackService;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackHandlingCommand;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackManagementQuery;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackQualityTaskConversionCommand;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackSampleConversionCommand;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import org.springframework.format.annotation.DateTimeFormat;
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
import tools.jackson.databind.JsonNode;

/**
 * 管理端消息反馈接口。
 */
@Tag(name = "消息反馈")
@Validated
@RestController
@RequestMapping("/api/admin/v1/quality/feedback")
public class FeedbackController {

    private final FeedbackService service;

    /**
     * 创建反馈管理接口。
     *
     * @param service 反馈服务
     */
    public FeedbackController(FeedbackService service) {
        this.service = service;
    }

    /**
     * 分页查询消息反馈。
     *
     * @param page 页码
     * @param size 每页数量
     * @param createdFrom 创建时间开始值
     * @param createdTo 创建时间结束值
     * @param agentId Agent 主键
     * @param channelId 渠道主键
     * @param subjectKeyHash 主体摘要
     * @param feedbackType 反馈类型
     * @param handlingStatus 处理状态
     * @param optimizationStatus 优化状态
     * @return 反馈分页
     */
    @Operation(summary = "查询消息反馈")
    @GetMapping
    public FeedbackPage list(
            @RequestParam(name = "page", defaultValue = "1") @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "createdFrom", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            OffsetDateTime createdFrom,
            @RequestParam(name = "createdTo", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            OffsetDateTime createdTo,
            @RequestParam(name = "agentId", required = false) Long agentId,
            @RequestParam(name = "channelId", required = false) Long channelId,
            @RequestParam(name = "subjectKeyHash", required = false)
            String subjectKeyHash,
            @RequestParam(name = "feedbackType", required = false)
            String feedbackType,
            @RequestParam(name = "handlingStatus", required = false)
            String handlingStatus,
            @RequestParam(name = "optimizationStatus", required = false)
            String optimizationStatus) {
        return service.list(new FeedbackManagementQuery(
                page,
                size,
                createdFrom,
                createdTo,
                agentId,
                channelId,
                subjectKeyHash,
                feedbackType,
                handlingStatus,
                optimizationStatus));
    }

    /**
     * 保存反馈处理信息。
     *
     * @param command 处理命令
     * @return 更新后的反馈
     */
    @Operation(summary = "处理消息反馈")
    @PutMapping
    public FeedbackRecord handle(
            @Valid @RequestBody FeedbackHandlingCommand command) {
        return service.handle(command);
    }

    /**
     * 将反馈转换为评测样本。
     *
     * @param feedbackId 反馈主键
     * @param request 转换请求
     * @return 新评测样本
     */
    @Operation(summary = "将反馈转换为评测样本")
    @PostMapping("/{feedbackId}/evaluation-samples")
    @ResponseStatus(HttpStatus.CREATED)
    public SampleRecord convertToSample(
            @PathVariable("feedbackId") long feedbackId,
            @Valid @RequestBody FeedbackSampleConversionRequest request) {
        return service.convertToSample(feedbackId, request.toCommand());
    }

    /**
     * 将反馈转换为质量任务。
     *
     * @param feedbackId 反馈主键
     * @param request 转换请求
     * @return 新质量任务
     */
    @Operation(summary = "将反馈转换为质量任务")
    @PostMapping("/{feedbackId}/quality-tasks")
    @ResponseStatus(HttpStatus.CREATED)
    public QualityTaskRecord convertToQualityTask(
            @PathVariable("feedbackId") long feedbackId,
            @Valid @RequestBody FeedbackQualityTaskConversionRequest request) {
        return service.convertToQualityTask(
                feedbackId,
                request.toCommand());
    }

    @Schema(name = "FeedbackSampleConversionRequest")
    public record FeedbackSampleConversionRequest(
            @Positive long datasetId,
            @Size(max = 20000) String expectedAnswer,
            @NotNull JsonNode knowledgeScope,
            @NotNull JsonNode tags) {

        /**
         * 转换为反馈转样本命令。
         *
         * @return 转换命令
         */
        public FeedbackSampleConversionCommand toCommand() {
            return new FeedbackSampleConversionCommand(
                    datasetId,
                    expectedAnswer,
                    knowledgeScope,
                    tags);
        }
    }

    @Schema(name = "FeedbackQualityTaskConversionRequest")
    public record FeedbackQualityTaskConversionRequest(
            @Size(max = 200) String title,
            @Positive Long knowledgeBaseId,
            String rootCause,
            String handlingSuggestion,
            @Positive Long assigneeUserId,
            @NotBlank String priority,
            LocalDate dueDate,
            @NotBlank String status,
            String acceptanceRecord) {

        /**
         * 转换为反馈转质量任务命令。
         *
         * @return 转换命令
         */
        public FeedbackQualityTaskConversionCommand toCommand() {
            return new FeedbackQualityTaskConversionCommand(
                    title,
                    knowledgeBaseId,
                    rootCause,
                    handlingSuggestion,
                    assigneeUserId,
                    priority,
                    dueDate,
                    status,
                    acceptanceRecord);
        }
    }
}
