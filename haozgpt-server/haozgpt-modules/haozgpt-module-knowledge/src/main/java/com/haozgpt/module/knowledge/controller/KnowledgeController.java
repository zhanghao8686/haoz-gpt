package com.haozgpt.module.knowledge.controller;

import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchResult;
import com.haozgpt.module.knowledge.service.KnowledgeBaseService;
import com.haozgpt.module.knowledge.service.KnowledgeBaseService.KnowledgeBaseCommand;
import com.haozgpt.module.knowledge.service.KnowledgeBaseService.KnowledgeBaseUpdateCommand;
import com.haozgpt.module.knowledge.service.KnowledgeBaseService.KnowledgeBaseView;
import com.haozgpt.module.knowledge.service.KnowledgeDocumentService;
import com.haozgpt.module.knowledge.service.KnowledgeDocumentService.DocumentView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "知识库")
@RestController
@RequestMapping("/api/admin/v1")
public class KnowledgeController {

    private final KnowledgeBaseService knowledgeBaseService;
    private final KnowledgeDocumentService documentService;
    private final KnowledgeRetrievalApi retrievalApi;

    /**
     * 创建知识库管理接口。
     *
     * @param knowledgeBaseService 知识库服务
     * @param documentService 文档服务
     * @param retrievalApi 知识检索能力
     */
    public KnowledgeController(
            KnowledgeBaseService knowledgeBaseService,
            KnowledgeDocumentService documentService,
            KnowledgeRetrievalApi retrievalApi) {
        this.knowledgeBaseService = knowledgeBaseService;
        this.documentService = documentService;
        this.retrievalApi = retrievalApi;
    }

    /**
     * 查询全部知识库。
     *
     * @return 知识库列表
     */
    @Operation(summary = "查询知识库")
    @GetMapping("/knowledge-bases")
    public List<KnowledgeBaseView> listKnowledgeBases() {
        return knowledgeBaseService.list();
    }

    /**
     * 按主键查询知识库详情。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 知识库详情
     */
    @Operation(summary = "查询知识库详情")
    @GetMapping("/knowledge-bases/{knowledgeBaseId}")
    public KnowledgeBaseView getKnowledgeBase(
            @PathVariable("knowledgeBaseId") long knowledgeBaseId) {
        return knowledgeBaseService.get(knowledgeBaseId);
    }

    /**
     * 创建知识库。
     *
     * @param request 创建请求
     * @return 新知识库
     */
    @Operation(summary = "创建知识库")
    @PostMapping("/knowledge-bases")
    @ResponseStatus(HttpStatus.CREATED)
    public KnowledgeBaseView createKnowledgeBase(
            @Valid @RequestBody KnowledgeBaseWriteRequest request) {
        return knowledgeBaseService.create(request.toCommand());
    }

    /**
     * 更新知识库或归档状态。
     *
     * @param knowledgeBaseId 知识库主键
     * @param request 更新请求
     * @return 更新后的知识库
     */
    @Operation(summary = "更新知识库")
    @PutMapping("/knowledge-bases/{knowledgeBaseId}")
    public KnowledgeBaseView updateKnowledgeBase(
            @PathVariable("knowledgeBaseId") long knowledgeBaseId,
            @Valid @RequestBody KnowledgeBaseUpdateRequest request) {
        return knowledgeBaseService.update(knowledgeBaseId, request.toCommand());
    }

    /**
     * 查询知识库下的文档和处理状态。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 文档列表
     */
    @Operation(summary = "查询知识库文档")
    @GetMapping("/knowledge-bases/{knowledgeBaseId}/documents")
    public List<DocumentView> listDocuments(
            @PathVariable("knowledgeBaseId") long knowledgeBaseId) {
        return documentService.listDocuments(knowledgeBaseId);
    }

    /**
     * 流式上传一份知识文档。
     *
     * @param knowledgeBaseId 知识库主键
     * @param file 上传文件
     * @return 文档处理状态
     */
    @Operation(summary = "上传知识文档")
    @PostMapping(
            value = "/knowledge-bases/{knowledgeBaseId}/documents",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public DocumentView uploadDocument(
            @PathVariable("knowledgeBaseId") long knowledgeBaseId,
            @RequestPart("file") MultipartFile file) throws IOException {
        return documentService.upload(
                knowledgeBaseId,
                file.getOriginalFilename(),
                file.getContentType(),
                file.getSize(),
                file.getInputStream());
    }

    /**
     * 重试一份处理失败且原文件仍存在的文档。
     *
     * @param documentId 文档主键
     * @return 更新后的文档状态
     */
    @Operation(summary = "重试知识文档处理")
    @PostMapping("/knowledge-documents/{documentId}/retry")
    public DocumentView retryDocument(@PathVariable("documentId") long documentId) {
        return documentService.retry(documentId);
    }

    /**
     * 发起知识文档异步删除。
     *
     * @param documentId 文档主键
     * @return 删除中的文档状态
     */
    @Operation(summary = "删除知识文档")
    @DeleteMapping("/knowledge-documents/{documentId}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DocumentView deleteDocument(@PathVariable("documentId") long documentId) {
        return documentService.delete(documentId);
    }

    /**
     * 从管理端测试知识库检索和引用结果。
     *
     * @param request 检索请求
     * @return 引用结果
     */
    @Operation(summary = "测试知识检索")
    @PostMapping("/knowledge-search")
    public SearchResult searchKnowledge(
            @Valid @RequestBody KnowledgeSearchRequest request) {
        return retrievalApi.search(request.toCommand());
    }

    @Schema(name = "KnowledgeBaseWriteRequest")
    public record KnowledgeBaseWriteRequest(
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(max = 500) String description,
            @Positive long embeddingModelConfigId) {

        /**
         * 转换为知识库创建命令。
         *
         * @return 创建命令
         */
        public KnowledgeBaseCommand toCommand() {
            return new KnowledgeBaseCommand(name, description, embeddingModelConfigId);
        }
    }

    @Schema(name = "KnowledgeBaseUpdateRequest")
    public record KnowledgeBaseUpdateRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 500) String description,
            String status,
            @Positive Long embeddingModelConfigId) {

        /**
         * 转换为知识库更新命令。
         *
         * @return 更新命令
         */
        public KnowledgeBaseUpdateCommand toCommand() {
            return new KnowledgeBaseUpdateCommand(
                    name,
                    description,
                    status,
                    embeddingModelConfigId);
        }
    }

    @Schema(name = "KnowledgeSearchRequest")
    public record KnowledgeSearchRequest(
            @jakarta.validation.constraints.NotEmpty List<@Positive Long> knowledgeBaseIds,
            @NotBlank @Size(max = 4000) String query,
            String mode,
            @Positive Long rerankModelConfigId,
            @jakarta.validation.constraints.DecimalMin("0.0")
                    @jakarta.validation.constraints.DecimalMax("1.0")
                    Double minimumRelevance,
            @Positive @jakarta.validation.constraints.Max(3000) Integer citationTokenBudget) {

        /**
         * 转换为知识检索命令。
         *
         * @return 知识检索命令
         */
        public KnowledgeRetrievalApi.SearchRequest toCommand() {
            return new KnowledgeRetrievalApi.SearchRequest(
                    knowledgeBaseIds,
                    query,
                    mode,
                    rerankModelConfigId,
                    minimumRelevance,
                    citationTokenBudget);
        }
    }
}
