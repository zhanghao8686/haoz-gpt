package com.haozgpt.module.knowledge.controller;

import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchResult;
import com.haozgpt.module.knowledge.service.KnowledgeBaseService;
import com.haozgpt.module.knowledge.service.KnowledgeBaseService.KnowledgeBaseCommand;
import com.haozgpt.module.knowledge.service.KnowledgeBaseService.KnowledgeBaseView;
import com.haozgpt.module.knowledge.service.KnowledgeDocumentService;
import com.haozgpt.module.knowledge.service.KnowledgeDocumentService.DocumentView;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.AnswerCommand;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.AnswerView;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.ChunkCommand;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.ChunkView;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.SearchCommand;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.TaskView;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiResourceType;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.api.OpenApiIdempotencyApi;
import com.haozgpt.module.system.api.OpenApiIdempotencyApi.IdempotencyDecision;
import com.haozgpt.web.error.HaozGptProblemException;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "知识库开放 API")
@RestController
public class OpenKnowledgeController {

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    private static final String IDEMPOTENCY_RESPONSE_BODY = "responseBody";
    private static final String TRACE_ID_HEADER = "X-Trace-Id";

    private final KnowledgeBaseService knowledgeBaseService;
    private final KnowledgeDocumentService documentService;
    private final KnowledgeOpenApiService openApiService;
    private final OpenApiAuthorizationApi authorizationApi;
    private final OpenApiIdempotencyApi idempotencyApi;

    /**
     * 创建知识库开放接口。
     *
     * @param knowledgeBaseService 知识库服务
     * @param documentService 文档服务
     * @param openApiService 开放知识服务
     * @param authorizationApi 开放认证接口
     * @param idempotencyApi 开放幂等接口
     */
    public OpenKnowledgeController(
            KnowledgeBaseService knowledgeBaseService,
            KnowledgeDocumentService documentService,
            KnowledgeOpenApiService openApiService,
            OpenApiAuthorizationApi authorizationApi,
            OpenApiIdempotencyApi idempotencyApi) {
        this.knowledgeBaseService = knowledgeBaseService;
        this.documentService = documentService;
        this.openApiService = openApiService;
        this.authorizationApi = authorizationApi;
        this.idempotencyApi = idempotencyApi;
    }

    /**
     * 查询当前 Key 可访问的知识库。
     *
     * @param request HTTP 请求
     * @return 知识库列表
     */
    @Operation(summary = "查询知识库")
    @GetMapping("/api/open/v1/knowledge-bases")
    public List<OpenKnowledgeBaseView> listKnowledgeBases(
            HttpServletRequest request) {
        OpenApiRequestContext context = authorize(
                request,
                OpenApiScope.KNOWLEDGE_READ,
                OpenApiResourceType.NONE,
                null);
        return knowledgeBaseService.list().stream()
                .filter(view -> context.allowsResource(
                        OpenApiResourceType.KNOWLEDGE_BASE,
                        view.id()))
                .map(this::toOpenView)
                .toList();
    }

    /**
     * 创建知识库。
     *
     * @param command 创建参数
     * @param idempotencyKey 幂等键
     * @param request HTTP 请求
     * @return 创建结果
     */
    @Operation(summary = "创建知识库")
    @PostMapping("/api/open/v1/knowledge-bases")
    public ResponseEntity<?> createKnowledgeBase(
            @Valid @RequestBody KnowledgeBaseRequest command,
            @RequestHeader(IDEMPOTENCY_HEADER) String idempotencyKey,
            HttpServletRequest request) {
        OpenApiRequestContext context = authorize(
                request,
                OpenApiScope.KNOWLEDGE_WRITE,
                OpenApiResourceType.NONE,
                null);
        IdempotencyDecision decision = begin(
                context,
                "knowledge-base-create",
                idempotencyKey,
                command);
        if (decision.replay()) {
            return replay(decision);
        }
        return executeIdempotently(
                decision,
                HttpStatus.CREATED,
                "KNOWLEDGE_BASE",
                () -> toOpenView(knowledgeBaseService.create(
                        new KnowledgeBaseCommand(
                                command.name(),
                                command.description(),
                                command.embeddingModelConfigId()))),
                view -> String.valueOf(view.id()));
    }

    /**
     * 上传知识文档并返回异步处理状态。
     *
     * @param knowledgeBaseId 知识库主键
     * @param file 上传文件
     * @param idempotencyKey 幂等键
     * @param request HTTP 请求
     * @return 文档状态
     */
    @Operation(summary = "上传知识文档")
    @PostMapping(
            path = "/api/open/v1/knowledge-bases/{knowledgeBaseId}/documents",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> uploadDocument(
            @PathVariable("knowledgeBaseId") long knowledgeBaseId,
            @RequestPart("file") MultipartFile file,
            @RequestHeader(IDEMPOTENCY_HEADER) String idempotencyKey,
            HttpServletRequest request) throws IOException {
        OpenApiRequestContext context = authorize(
                request,
                OpenApiScope.KNOWLEDGE_WRITE,
                OpenApiResourceType.KNOWLEDGE_BASE,
                knowledgeBaseId);
        byte[] content = file.getBytes();
        UploadDigest digest = new UploadDigest(
                file.getOriginalFilename(),
                file.getContentType(),
                content.length,
                sha256(content));
        IdempotencyDecision decision = begin(
                context,
                "knowledge-document-upload",
                idempotencyKey,
                digest);
        if (decision.replay()) {
            return replay(decision);
        }
        return executeIdempotently(
                decision,
                HttpStatus.ACCEPTED,
                "KNOWLEDGE_DOCUMENT",
                () -> toOpenView(documentService.upload(
                        knowledgeBaseId,
                        file.getOriginalFilename(),
                        file.getContentType(),
                        content.length,
                        new ByteArrayInputStream(content))),
                view -> String.valueOf(view.id()));
    }

    /**
     * 查询知识处理任务。
     *
     * @param taskId 任务主键
     * @param request HTTP 请求
     * @return 任务状态
     */
    @Operation(summary = "查询知识任务")
    @GetMapping("/api/open/v1/knowledge-tasks/{taskId}")
    public TaskView getTask(
            @PathVariable("taskId") long taskId,
            HttpServletRequest request) {
        TaskView task = openApiService.getTask(taskId);
        authorize(
                request,
                OpenApiScope.KNOWLEDGE_READ,
                OpenApiResourceType.KNOWLEDGE_BASE,
                task.knowledgeBaseId());
        return task;
    }

    /**
     * 查询文档活动分片。
     *
     * @param documentId 文档主键
     * @param request HTTP 请求
     * @return 分片列表
     */
    @Operation(summary = "查询知识分片")
    @GetMapping("/api/open/v1/knowledge-documents/{documentId}/chunks")
    public List<ChunkView> listChunks(
            @PathVariable("documentId") long documentId,
            HttpServletRequest request) {
        authorizeDocument(request, OpenApiScope.KNOWLEDGE_READ, documentId);
        return openApiService.listChunks(documentId);
    }

    /**
     * 替换文档活动分片。
     *
     * @param documentId 文档主键
     * @param command 分片参数
     * @param idempotencyKey 幂等键
     * @param request HTTP 请求
     * @return 更新后的分片
     */
    @Operation(summary = "替换知识分片")
    @PutMapping("/api/open/v1/knowledge-documents/{documentId}/chunks")
    public ResponseEntity<?> replaceChunks(
            @PathVariable("documentId") long documentId,
            @Valid @RequestBody ChunkReplaceRequest command,
            @RequestHeader(IDEMPOTENCY_HEADER) String idempotencyKey,
            HttpServletRequest request) {
        OpenApiRequestContext context =
                authorizeDocument(request, OpenApiScope.KNOWLEDGE_WRITE, documentId);
        IdempotencyDecision decision = begin(
                context,
                "knowledge-chunks-replace",
                idempotencyKey,
                command);
        if (decision.replay()) {
            return replay(decision);
        }
        return executeIdempotently(
                decision,
                HttpStatus.OK,
                "KNOWLEDGE_DOCUMENT",
                () -> openApiService.replaceChunks(
                        documentId,
                        command.chunks().stream()
                                .map(chunk -> new ChunkCommand(
                                        chunk.headingPath(),
                                        chunk.pageNumber(),
                                        chunk.content()))
                                .toList()),
                chunks -> String.valueOf(documentId));
    }

    /**
     * 删除文档活动分片。
     *
     * @param documentId 文档主键
     * @param idempotencyKey 幂等键
     * @param request HTTP 请求
     * @return 空响应
     */
    @Operation(summary = "删除知识分片")
    @DeleteMapping("/api/open/v1/knowledge-documents/{documentId}/chunks")
    public ResponseEntity<Void> deleteChunks(
            @PathVariable("documentId") long documentId,
            @RequestHeader(IDEMPOTENCY_HEADER) String idempotencyKey,
            HttpServletRequest request) {
        OpenApiRequestContext context =
                authorizeDocument(request, OpenApiScope.KNOWLEDGE_WRITE, documentId);
        IdempotencyDecision decision = begin(
                context,
                "knowledge-chunks-delete",
                idempotencyKey,
                Map.of("documentId", documentId));
        if (!decision.replay()) {
            try {
                openApiService.deleteChunks(documentId);
                idempotencyApi.complete(
                        decision.recordId(),
                        "KNOWLEDGE_DOCUMENT",
                        String.valueOf(documentId),
                        HttpStatus.NO_CONTENT.value(),
                        Map.of());
            } catch (RuntimeException exception) {
                failIdempotency(decision, exception);
                throw exception;
            }
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * 在指定知识库内执行检索。
     *
     * @param knowledgeBaseId 知识库主键
     * @param command 检索参数
     * @param request HTTP 请求
     * @return 检索结果
     */
    @Operation(summary = "检索知识库")
    @PostMapping("/api/open/v1/knowledge-bases/{knowledgeBaseId}/search")
    public SearchResult search(
            @PathVariable("knowledgeBaseId") long knowledgeBaseId,
            @Valid @RequestBody SearchRequestDto command,
            HttpServletRequest request) {
        authorize(
                request,
                OpenApiScope.KNOWLEDGE_SEARCH,
                OpenApiResourceType.KNOWLEDGE_BASE,
                knowledgeBaseId);
        return openApiService.search(
                knowledgeBaseId,
                command.toCommand());
    }

    /**
     * 在指定知识库内生成完整回答。
     *
     * @param knowledgeBaseId 知识库主键
     * @param command 问答参数
     * @param request HTTP 请求
     * @return 完整回答
     */
    @Operation(summary = "知识库问答")
    @PostMapping("/api/open/v1/knowledge-bases/{knowledgeBaseId}/answers")
    public AnswerView answer(
            @PathVariable("knowledgeBaseId") long knowledgeBaseId,
            @Valid @RequestBody AnswerRequest command,
            HttpServletRequest request) {
        authorize(
                request,
                OpenApiScope.KNOWLEDGE_CHAT,
                OpenApiResourceType.KNOWLEDGE_BASE,
                knowledgeBaseId);
        String requestId = HaozGptRequestIdFilter.currentRequestId(
                request.getHeader(HaozGptRequestIdFilter.REQUEST_ID_HEADER));
        return openApiService.answer(
                knowledgeBaseId,
                new AnswerCommand(
                        command.query(),
                        command.chatModelConfigId(),
                        command.mode(),
                        command.rerankModelConfigId(),
                        command.minimumRelevance(),
                        command.citationTokenBudget(),
                        command.topK(),
                        requestId,
                        traceId(request, requestId)));
    }

    /**
     * 校验文档所属知识库的开放权限。
     *
     * @param request HTTP 请求
     * @param scope 要求的 Scope
     * @param documentId 文档主键
     * @return 开放请求上下文
     */
    private OpenApiRequestContext authorizeDocument(
            HttpServletRequest request,
            OpenApiScope scope,
            long documentId) {
        return authorize(
                request,
                scope,
                OpenApiResourceType.KNOWLEDGE_BASE,
                openApiService.getDocumentKnowledgeBaseId(documentId));
    }

    /**
     * 调用统一开放认证接口。
     *
     * @param request HTTP 请求
     * @param scope 要求的 Scope
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @return 开放请求上下文
     */
    private OpenApiRequestContext authorize(
            HttpServletRequest request,
            OpenApiScope scope,
            OpenApiResourceType resourceType,
            Long resourceId) {
        return authorizationApi.authorize(request, scope, resourceType, resourceId);
    }

    /**
     * 领取开放写请求的幂等记录。
     *
     * @param context 开放请求上下文
     * @param endpointCode 接口编码
     * @param idempotencyKey 幂等键
     * @param body 请求摘要对象
     * @return 幂等决定
     */
    private IdempotencyDecision begin(
            OpenApiRequestContext context,
            String endpointCode,
            String idempotencyKey,
            Object body) {
        return idempotencyApi.begin(
                context,
                endpointCode,
                idempotencyKey,
                body,
                OffsetDateTime.now(ZoneOffset.UTC).plusHours(24));
    }

    /**
     * 返回已经保存的幂等结果摘要。
     *
     * @param decision 幂等决定
     * @return 重放响应
     */
    private ResponseEntity<?> replay(
            IdempotencyDecision decision) {
        Object responseBody = decision.responseSummary()
                .get(IDEMPOTENCY_RESPONSE_BODY);
        return ResponseEntity.status(
                        decision.responseStatus() == null
                                ? HttpStatus.OK.value()
                                : decision.responseStatus())
                .body(responseBody == null
                        ? decision.responseSummary()
                        : responseBody);
    }

    /**
     * 执行并终结一个返回响应体的幂等写请求。
     *
     * @param decision 已领取的幂等决定
     * @param responseStatus 成功状态
     * @param resourceType 结果资源类型
     * @param operation 业务写入
     * @param resourceId 结果资源标识
     * @return 首次业务响应
     */
    private <T> ResponseEntity<?> executeIdempotently(
            IdempotencyDecision decision,
            HttpStatus responseStatus,
            String resourceType,
            Supplier<T> operation,
            Function<T, String> resourceId) {
        try {
            T responseBody = operation.get();
            idempotencyApi.complete(
                    decision.recordId(),
                    resourceType,
                    resourceId.apply(responseBody),
                    responseStatus.value(),
                    Map.of(IDEMPOTENCY_RESPONSE_BODY, responseBody));
            return ResponseEntity.status(responseStatus).body(responseBody);
        } catch (RuntimeException exception) {
            failIdempotency(decision, exception);
            throw exception;
        }
    }

    /**
     * 使用原异常信息终结失败的幂等请求。
     *
     * @param decision 已领取的幂等决定
     * @param exception 业务异常
     */
    private void failIdempotency(
            IdempotencyDecision decision,
            RuntimeException exception) {
        if (exception instanceof HaozGptProblemException problem) {
            idempotencyApi.fail(
                    decision.recordId(),
                    problem.status().value(),
                    Map.of(
                            "type", problem.type(),
                            "title", problem.title(),
                            "detail", problem.getMessage()));
            return;
        }
        idempotencyApi.fail(
                decision.recordId(),
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                Map.of(
                        "type", "open-knowledge-write-failed",
                        "title", "知识开放写入失败",
                        "detail", "知识开放写入未完成"));
    }

    /**
     * 转换知识库开放视图。
     *
     * @param view 管理服务视图
     * @return 开放视图
     */
    private OpenKnowledgeBaseView toOpenView(KnowledgeBaseView view) {
        return new OpenKnowledgeBaseView(
                view.id(),
                view.name(),
                view.description(),
                view.embeddingModelConfigId(),
                view.status(),
                view.activeIndexVersion());
    }

    /**
     * 转换文档开放视图。
     *
     * @param view 管理服务视图
     * @return 开放视图
     */
    private OpenDocumentView toOpenView(DocumentView view) {
        return new OpenDocumentView(
                view.id(),
                view.knowledgeBaseId(),
                view.fileName(),
                view.contentType(),
                view.contentSize(),
                view.processingStatus(),
                view.failedStage(),
                view.errorSummary(),
                view.activeIndexVersion(),
                view.chunkCount(),
                view.updatedAt());
    }

    /**
     * 读取或回退 Trace ID。
     *
     * @param request HTTP 请求
     * @param requestId 请求标识
     * @return Trace ID
     */
    private String traceId(HttpServletRequest request, String requestId) {
        String traceId = request.getHeader(TRACE_ID_HEADER);
        return traceId == null
                        || traceId.isBlank()
                        || traceId.length() > 64
                ? requestId
                : traceId.trim();
    }

    /**
     * 计算上传内容摘要。
     *
     * @param content 文件内容
     * @return SHA-256 十六进制摘要
     */
    private String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", exception);
        }
    }

    public record KnowledgeBaseRequest(
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(max = 500) String description,
            @Positive long embeddingModelConfigId) {
    }

    public record OpenKnowledgeBaseView(
            long id,
            String name,
            String description,
            long embeddingModelConfigId,
            String status,
            Long activeIndexVersion) {
    }

    public record OpenDocumentView(
            long id,
            long knowledgeBaseId,
            String fileName,
            String contentType,
            long contentSize,
            String processingStatus,
            String failedStage,
            String errorSummary,
            Long activeIndexVersion,
            int chunkCount,
            java.time.Instant updatedAt) {
    }

    public record ChunkReplaceRequest(
            @NotEmpty @Size(max = 500) List<@Valid ChunkRequest> chunks) {
    }

    public record ChunkRequest(
            @Size(max = 1000) String headingPath,
            @Positive Integer pageNumber,
            @NotBlank @Size(max = 20000) String content) {
    }

    public record SearchRequestDto(
            @NotBlank @Size(max = 20000) String query,
            String mode,
            @Positive Long rerankModelConfigId,
            Double minimumRelevance,
            Integer citationTokenBudget,
            Integer topK) {

        /**
         * 转换为开放知识检索命令。
         *
         * @return 检索命令
         */
        public SearchCommand toCommand() {
            return new SearchCommand(
                    query,
                    mode,
                    rerankModelConfigId,
                    minimumRelevance,
                    citationTokenBudget,
                    topK);
        }
    }

    public record AnswerRequest(
            @NotBlank @Size(max = 20000) String query,
            @Positive long chatModelConfigId,
            String mode,
            @Positive Long rerankModelConfigId,
            Double minimumRelevance,
            Integer citationTokenBudget,
            Integer topK) {
    }

    private record UploadDigest(
            String fileName,
            String contentType,
            long contentLength,
            String sha256) {
    }
}
