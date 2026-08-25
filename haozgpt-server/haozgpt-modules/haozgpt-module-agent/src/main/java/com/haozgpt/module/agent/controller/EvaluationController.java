package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.repository.EvaluationRepository.DatasetRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationResultRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationRunRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository.SampleRecord;
import com.haozgpt.module.agent.service.EvaluationService;
import com.haozgpt.module.agent.service.EvaluationService.DatasetCommand;
import com.haozgpt.module.agent.service.EvaluationService.EvaluationRunCommand;
import com.haozgpt.module.agent.service.EvaluationService.SampleCommand;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * 管理端评测数据集、样本和运行接口。
 */
@Tag(name = "Agent 评测")
@Validated
@RestController
@RequestMapping("/api/admin/v1/quality")
public class EvaluationController {

    private final EvaluationService service;

    /**
     * 创建评测管理接口。
     *
     * @param service 评测服务
     */
    public EvaluationController(EvaluationService service) {
        this.service = service;
    }

    /**
     * 查询全部评测数据集。
     *
     * @return 数据集列表
     */
    @Operation(summary = "查询评测数据集")
    @GetMapping("/evaluation-datasets")
    public List<DatasetRecord> datasets() {
        return service.datasets();
    }

    /**
     * 创建评测数据集。
     *
     * @param request 数据集请求
     * @return 新数据集
     */
    @Operation(summary = "创建评测数据集")
    @PostMapping("/evaluation-datasets")
    @ResponseStatus(HttpStatus.CREATED)
    public DatasetRecord createDataset(
            @Valid @RequestBody DatasetRequest request) {
        return service.createDataset(request.toCommand());
    }

    /**
     * 查询数据集当前样本。
     *
     * @param datasetId 数据集主键
     * @return 样本列表
     */
    @Operation(summary = "查询评测样本")
    @GetMapping("/evaluation-datasets/{datasetId}/samples")
    public List<SampleRecord> samples(
            @PathVariable("datasetId") @Positive long datasetId) {
        return service.samples(datasetId);
    }

    /**
     * 新增评测样本。
     *
     * @param datasetId 数据集主键
     * @param request 样本请求
     * @return 新样本
     */
    @Operation(summary = "新增评测样本")
    @PostMapping("/evaluation-datasets/{datasetId}/samples")
    @ResponseStatus(HttpStatus.CREATED)
    public SampleRecord addSample(
            @PathVariable("datasetId") @Positive long datasetId,
            @Valid @RequestBody SampleRequest request) {
        return service.addSample(datasetId, request.toCommand());
    }

    /**
     * 修改评测样本。
     *
     * @param datasetId 数据集主键
     * @param sampleId 样本主键
     * @param request 样本请求
     * @return 更新后的样本
     */
    @Operation(summary = "修改评测样本")
    @PutMapping("/evaluation-datasets/{datasetId}/samples/{sampleId}")
    public SampleRecord updateSample(
            @PathVariable("datasetId") @Positive long datasetId,
            @PathVariable("sampleId") @Positive long sampleId,
            @Valid @RequestBody SampleRequest request) {
        return service.updateSample(
                datasetId,
                sampleId,
                request.toCommand());
    }

    /**
     * 删除评测样本。
     *
     * @param datasetId 数据集主键
     * @param sampleId 样本主键
     */
    @Operation(summary = "删除评测样本")
    @DeleteMapping("/evaluation-datasets/{datasetId}/samples/{sampleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSample(
            @PathVariable("datasetId") @Positive long datasetId,
            @PathVariable("sampleId") @Positive long sampleId) {
        service.deleteSample(datasetId, sampleId);
    }

    /**
     * 启动批量评测。
     *
     * @param request 评测运行请求
     * @return 新评测运行
     */
    @Operation(summary = "启动批量评测")
    @PostMapping("/evaluation-runs")
    @ResponseStatus(HttpStatus.CREATED)
    public EvaluationRunRecord start(
            @Valid @RequestBody EvaluationRunRequest request) {
        return service.start(request.toCommand());
    }

    /**
     * 查询评测运行。
     *
     * @param runId 评测运行主键
     * @return 评测运行
     */
    @Operation(summary = "查询评测运行")
    @GetMapping("/evaluation-runs/{runId}")
    public EvaluationRunRecord run(
            @PathVariable("runId") @Positive long runId) {
        return service.run(runId);
    }

    /**
     * 查询评测逐样本结果。
     *
     * @param runId 评测运行主键
     * @return 评测结果列表
     */
    @Operation(summary = "查询评测结果")
    @GetMapping("/evaluation-runs/{runId}/results")
    public List<EvaluationResultRecord> results(
            @PathVariable("runId") @Positive long runId) {
        return service.results(runId);
    }

    /**
     * 请求取消评测运行。
     *
     * @param runId 评测运行主键
     * @return 取消后的评测运行
     */
    @Operation(summary = "取消评测运行")
    @PostMapping("/evaluation-runs/{runId}/cancel")
    public EvaluationRunRecord cancel(
            @PathVariable("runId") @Positive long runId) {
        return service.cancel(runId);
    }

    /**
     * 保存人工评测分数。
     *
     * @param resultId 评测结果主键
     * @param request 人工评分请求
     * @return 更新后的评测结果
     */
    @Operation(summary = "保存人工评测分数")
    @PutMapping("/evaluation-results/{resultId}/human-score")
    public EvaluationResultRecord scoreHuman(
            @PathVariable("resultId") @Positive long resultId,
            @Valid @RequestBody HumanScoreRequest request) {
        return service.scoreHuman(resultId, request.humanScore());
    }

    @Schema(name = "EvaluationDatasetRequest")
    public record DatasetRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 1000) String description,
            @NotBlank String status) {

        /**
         * 转换为数据集服务命令。
         *
         * @return 数据集命令
         */
        public DatasetCommand toCommand() {
            return new DatasetCommand(name, description, status);
        }
    }

    @Schema(name = "EvaluationSampleRequest")
    public record SampleRequest(
            @NotBlank @Size(max = 20000) String question,
            @Size(max = 20000) String expectedAnswer,
            @NotNull JsonNode knowledgeScope,
            @NotNull JsonNode tags,
            @Positive Long sourceFeedbackId,
            boolean enabled) {

        /**
         * 转换为样本服务命令。
         *
         * @return 样本命令
         */
        public SampleCommand toCommand() {
            return new SampleCommand(
                    question,
                    expectedAnswer,
                    knowledgeScope,
                    tags,
                    sourceFeedbackId,
                    enabled);
        }
    }

    @Schema(name = "EvaluationRunRequest")
    public record EvaluationRunRequest(
            @Positive long datasetId,
            @Positive long agentId,
            @Positive long publicationVersion,
            @NotBlank String evaluationType,
            @Positive Long evaluatorModelConfigId,
            @NotNull JsonNode evaluationConfig) {

        /**
         * 转换为评测运行服务命令。
         *
         * @return 评测运行命令
         */
        public EvaluationRunCommand toCommand() {
            return new EvaluationRunCommand(
                    datasetId,
                    agentId,
                    publicationVersion,
                    evaluationType,
                    evaluatorModelConfigId,
                    evaluationConfig);
        }
    }

    @Schema(name = "HumanEvaluationScoreRequest")
    public record HumanScoreRequest(
            @NotNull
            @DecimalMin("0.0")
            @DecimalMax("1.0")
            BigDecimal humanScore) {
    }
}
