package com.haozgpt.module.knowledge.controller;

import com.haozgpt.module.knowledge.service.KnowledgeImportService;
import com.haozgpt.module.knowledge.service.KnowledgeImportService.ConfirmationView;
import com.haozgpt.module.knowledge.service.KnowledgeImportService.ImportBatchView;
import com.haozgpt.module.knowledge.service.KnowledgeImportService.ImportParametersCommand;
import com.haozgpt.module.knowledge.service.KnowledgeImportService.PreviewPageView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 知识库四步导入管理接口。
 */
@Tag(name = "知识库导入")
@RestController
@RequestMapping("/api/admin/v1")
public class KnowledgeImportController {

    private final KnowledgeImportService importService;

    /**
     * 创建知识导入控制器。
     *
     * @param importService 知识导入服务
     */
    public KnowledgeImportController(KnowledgeImportService importService) {
        this.importService = importService;
    }

    /**
     * 创建空导入批次。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 批次视图
     */
    @Operation(summary = "创建知识导入批次")
    @PostMapping("/knowledge-bases/{knowledgeBaseId}/import-batches")
    @ResponseStatus(HttpStatus.CREATED)
    public ImportBatchView createBatch(
            @PathVariable("knowledgeBaseId") long knowledgeBaseId) {
        return importService.createBatch(knowledgeBaseId);
    }

    /**
     * 恢复导入批次。
     *
     * @param batchId 批次主键
     * @return 批次视图
     */
    @Operation(summary = "查询知识导入批次")
    @GetMapping("/knowledge-import-batches/{batchId}")
    public ImportBatchView getBatch(@PathVariable("batchId") long batchId) {
        return importService.getBatch(batchId);
    }

    /**
     * 暂存多份待导入文件。
     *
     * @param batchId 批次主键
     * @param files 上传文件
     * @return 更新后的批次
     */
    @Operation(summary = "上传知识导入暂存文件")
    @PostMapping(
            value = "/knowledge-import-batches/{batchId}/files",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImportBatchView uploadFiles(
            @PathVariable("batchId") long batchId,
            @RequestPart("files") List<MultipartFile> files) {
        return importService.addFiles(batchId, files);
    }

    /**
     * 移除一份暂存文件。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键
     */
    @Operation(summary = "移除知识导入暂存文件")
    @DeleteMapping("/knowledge-import-batches/{batchId}/files/{fileId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeFile(
            @PathVariable("batchId") long batchId,
            @PathVariable("fileId") long fileId) {
        importService.removeFile(batchId, fileId);
    }

    /**
     * 保存导入参数并使旧预览失效。
     *
     * @param batchId 批次主键
     * @param request 参数请求
     * @return 更新后的批次
     */
    @Operation(summary = "保存知识导入参数")
    @PutMapping("/knowledge-import-batches/{batchId}/parameters")
    public ImportBatchView saveParameters(
            @PathVariable("batchId") long batchId,
            @Valid @RequestBody ImportParametersRequest request) {
        return importService.saveParameters(batchId, request.toCommand());
    }

    /**
     * 启动当前参数代次的异步预览。
     *
     * @param batchId 批次主键
     * @return 更新后的批次
     */
    @Operation(summary = "生成知识导入预览")
    @PostMapping("/knowledge-import-batches/{batchId}/preview")
    public ImportBatchView startPreview(@PathVariable("batchId") long batchId) {
        return importService.startPreview(batchId);
    }

    /**
     * 分页读取当前预览。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键，可为空
     * @param page 页码
     * @param size 每页数量
     * @return 预览页
     */
    @Operation(summary = "查询知识导入预览")
    @GetMapping("/knowledge-import-batches/{batchId}/preview")
    public PreviewPageView getPreview(
            @PathVariable("batchId") long batchId,
            @RequestParam(name = "fileId", required = false) Long fileId,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return importService.getPreview(batchId, fileId, page, size);
    }

    /**
     * 幂等确认当前预览并创建正式文档。
     *
     * @param batchId 批次主键
     * @param idempotencyKey 客户端幂等键
     * @return 确认结果
     */
    @Operation(summary = "确认知识导入")
    @PostMapping("/knowledge-import-batches/{batchId}/confirm")
    public ConfirmationView confirmBatch(
            @PathVariable("batchId") long batchId,
            @RequestHeader("Idempotency-Key") String idempotencyKey) {
        return importService.confirmBatch(batchId, idempotencyKey);
    }

    /**
     * 放弃未确认导入批次。
     *
     * @param batchId 批次主键
     */
    @Operation(summary = "放弃知识导入批次")
    @DeleteMapping("/knowledge-import-batches/{batchId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void abandonBatch(@PathVariable("batchId") long batchId) {
        importService.abandonBatch(batchId);
    }

    @Schema(name = "KnowledgeImportParametersRequest")
    public record ImportParametersRequest(
            @NotBlank String processingMode,
            @NotBlank String chunkStrategy,
            @Min(1) @Max(16000) int maxTokens,
            @Min(0) int overlapTokens,
            @Size(max = 200) String delimiterText,
            @Positive Long qaModelConfigId,
            String parserType,
            @Positive Long parserServiceConfigId,
            String parserFallbackPolicy) {

        /**
         * 转换为导入参数命令。
         *
         * @return 参数命令
         */
        public ImportParametersCommand toCommand() {
            return new ImportParametersCommand(
                    processingMode,
                    chunkStrategy,
                    maxTokens,
                    overlapTokens,
                    delimiterText,
                    qaModelConfigId,
                    parserType,
                    parserServiceConfigId,
                    parserFallbackPolicy);
        }
    }
}
