package com.haozgpt.module.knowledge.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.Citation;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchResult;
import com.haozgpt.module.knowledge.service.KnowledgeBaseService;
import com.haozgpt.module.knowledge.service.KnowledgeBaseService.KnowledgeBaseView;
import com.haozgpt.module.knowledge.service.KnowledgeDocumentService;
import com.haozgpt.module.knowledge.service.KnowledgeDocumentService.DocumentView;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.AnswerView;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.ChunkView;
import com.haozgpt.module.knowledge.service.KnowledgeOpenApiService.TaskView;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiResourceType;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.api.OpenApiIdempotencyApi;
import com.haozgpt.module.system.api.OpenApiIdempotencyApi.IdempotencyDecision;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OpenKnowledgeControllerTest {

    @Mock
    private KnowledgeBaseService knowledgeBaseService;

    @Mock
    private KnowledgeDocumentService documentService;

    @Mock
    private KnowledgeOpenApiService openApiService;

    @Mock
    private OpenApiAuthorizationApi authorizationApi;

    @Mock
    private OpenApiIdempotencyApi idempotencyApi;

    private MockMvc mockMvc;

    /**
     * 创建只包含知识开放接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(new OpenKnowledgeController(
                        knowledgeBaseService,
                        documentService,
                        openApiService,
                        authorizationApi,
                        idempotencyApi))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .addFilters(new HaozGptRequestIdFilter())
                .build();
        when(authorizationApi.authorize(any(), any(), any(), any()))
                .thenReturn(context());
        when(idempotencyApi.begin(any(), any(), any(), any(), any()))
                .thenReturn(new IdempotencyDecision(71L, false, null, Map.of()));
    }

    /**
     * 验证知识库创建、上传、任务和分片开放契约。
     */
    @Test
    void managesKnowledgeResourcesWithScopesAndIdempotency() throws Exception {
        when(knowledgeBaseService.create(any())).thenReturn(knowledgeBase());
        when(documentService.upload(
                        eq(9L),
                        eq("policy.md"),
                        eq("text/markdown"),
                        eq(6L),
                        any()))
                .thenReturn(document());
        when(openApiService.getTask(31L)).thenReturn(
                new TaskView(31L, 9L, 15L, "PROCESS_DOCUMENT", "RUNNING",
                        "INDEXING", 1, null, Instant.parse("2026-08-20T08:00:00Z")));
        when(openApiService.listChunks(15L)).thenReturn(List.of(
                new ChunkView(81L, 15L, 4L, 0, "薪资", null,
                        "固定发薪日为每月 10 日。", 12)));
        when(openApiService.replaceChunks(eq(15L), any())).thenReturn(
                List.of(new ChunkView(81L, 15L, 4L, 0, "薪资", null,
                        "固定发薪日为每月 10 日。", 12)));

        mockMvc.perform(post("/api/open/v1/knowledge-bases")
                        .header("Idempotency-Key", "create-kb-1")
                        .header(HaozGptRequestIdFilter.REQUEST_ID_HEADER, "req-create-kb")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"制度库",
                                  "description":"公司制度",
                                  "embeddingModelConfigId":2
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string(
                        HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                        "req-create-kb"))
                .andExpect(jsonPath("$.id").value(9))
                .andExpect(jsonPath("$.pendingEmbeddingModelConfigId").doesNotExist());

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "policy.md",
                "text/markdown",
                "salary".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/open/v1/knowledge-bases/9/documents")
                        .file(file)
                        .header("Idempotency-Key", "upload-1"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(15))
                .andExpect(jsonPath("$.processingStatus").value("PENDING"));

        mockMvc.perform(get("/api/open/v1/knowledge-tasks/31"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("INDEXING"));
        mockMvc.perform(get("/api/open/v1/knowledge-documents/15/chunks"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].content").value("固定发薪日为每月 10 日。"));
        mockMvc.perform(put("/api/open/v1/knowledge-documents/15/chunks")
                        .header("Idempotency-Key", "replace-chunks-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "chunks":[{
                                    "headingPath":"薪资",
                                    "content":"固定发薪日为每月 10 日。"
                                  }]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].position").value(0));

        verify(authorizationApi).authorize(
                any(),
                eq(OpenApiScope.KNOWLEDGE_WRITE),
                eq(OpenApiResourceType.NONE),
                eq(null));
        verify(authorizationApi).authorize(
                any(),
                eq(OpenApiScope.KNOWLEDGE_WRITE),
                eq(OpenApiResourceType.KNOWLEDGE_BASE),
                eq(9L));
    }

    /**
     * 验证检索和完整知识回答返回独立开放 DTO。
     */
    @Test
    void searchesAndAnswersWithoutLeakingManagementFields() throws Exception {
        Citation citation = new Citation(
                15L,
                "薪资与福利政策.md",
                "薪资",
                81L,
                "固定发薪日为每月 10 日。",
                0,
                12,
                4L,
                0.91,
                0.82,
                0.03,
                null,
                "SEMANTIC",
                null,
                1,
                "CONTENT",
                null,
                null);
        when(openApiService.search(eq(9L), any()))
                .thenReturn(new SearchResult(false, List.of(citation), List.of()));
        when(openApiService.answer(eq(9L), any()))
                .thenReturn(new AnswerView(
                        "固定发薪日为每月 10 日。",
                        false,
                        List.of(citation),
                        "req-answer",
                        "trace-answer"));

        mockMvc.perform(post("/api/open/v1/knowledge-bases/9/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"query":"固定发薪日是几号？","mode":"HYBRID","topK":5}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.citations[0].documentName")
                        .value("薪资与福利政策.md"))
                .andExpect(jsonPath("$.apiKey").doesNotExist());

        mockMvc.perform(post("/api/open/v1/knowledge-bases/9/answers")
                        .header(HaozGptRequestIdFilter.REQUEST_ID_HEADER, "req-answer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query":"固定发薪日是几号？",
                                  "chatModelConfigId":1
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("固定发薪日为每月 10 日。"))
                .andExpect(jsonPath("$.traceId").value("trace-answer"));

        verify(authorizationApi).authorize(
                any(),
                eq(OpenApiScope.KNOWLEDGE_SEARCH),
                eq(OpenApiResourceType.KNOWLEDGE_BASE),
                eq(9L));
        verify(authorizationApi).authorize(
                any(),
                eq(OpenApiScope.KNOWLEDGE_CHAT),
                eq(OpenApiResourceType.KNOWLEDGE_BASE),
                eq(9L));
    }

    /**
     * 验证分片替换重放直接返回首次保存的完整分片列表。
     */
    @Test
    void replaysCompleteChunkListWithSameSchema() throws Exception {
        ChunkView chunk = new ChunkView(
                81L,
                15L,
                4L,
                0,
                "薪资",
                2,
                "固定发薪日为每月 10 日。",
                12);
        when(openApiService.replaceChunks(eq(15L), any()))
                .thenReturn(List.of(chunk));
        when(idempotencyApi.begin(any(), any(), any(), any(), any()))
                .thenReturn(
                        new IdempotencyDecision(71L, false, null, Map.of()),
                        new IdempotencyDecision(
                                71L,
                                true,
                                HttpStatus.OK.value(),
                                Map.of("responseBody", List.of(chunk))));
        String requestBody = """
                {
                  "chunks":[{
                    "headingPath":"薪资",
                    "pageNumber":2,
                    "content":"固定发薪日为每月 10 日。"
                  }]
                }
                """;

        mockMvc.perform(put("/api/open/v1/knowledge-documents/15/chunks")
                        .header("Idempotency-Key", "replace-chunks-replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(81))
                .andExpect(jsonPath("$[0].documentId").value(15))
                .andExpect(jsonPath("$[0].indexVersion").value(4))
                .andExpect(jsonPath("$[0].position").value(0))
                .andExpect(jsonPath("$[0].headingPath").value("薪资"))
                .andExpect(jsonPath("$[0].pageNumber").value(2))
                .andExpect(jsonPath("$[0].content")
                        .value("固定发薪日为每月 10 日。"))
                .andExpect(jsonPath("$[0].tokenCount").value(12));
        mockMvc.perform(put("/api/open/v1/knowledge-documents/15/chunks")
                        .header("Idempotency-Key", "replace-chunks-replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(81))
                .andExpect(jsonPath("$[0].documentId").value(15))
                .andExpect(jsonPath("$[0].indexVersion").value(4))
                .andExpect(jsonPath("$[0].position").value(0))
                .andExpect(jsonPath("$[0].headingPath").value("薪资"))
                .andExpect(jsonPath("$[0].pageNumber").value(2))
                .andExpect(jsonPath("$[0].content")
                        .value("固定发薪日为每月 10 日。"))
                .andExpect(jsonPath("$[0].tokenCount").value(12));

        verify(idempotencyApi).complete(
                71L,
                "KNOWLEDGE_DOCUMENT",
                "15",
                HttpStatus.OK.value(),
                Map.of("responseBody", List.of(chunk)));
    }

    /**
     * 验证知识写入异常会终结已经领取的幂等记录。
     */
    @Test
    void finishesIdempotencyClaimWhenKnowledgeWriteFails() throws Exception {
        when(knowledgeBaseService.create(any()))
                .thenThrow(new com.haozgpt.web.error.HaozGptProblemException(
                        HttpStatus.BAD_REQUEST,
                        "knowledge-base-invalid",
                        "知识库参数无效",
                        "知识库名称冲突"));

        mockMvc.perform(post("/api/open/v1/knowledge-bases")
                        .header("Idempotency-Key", "create-kb-failure")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"制度库",
                                  "description":"公司制度",
                                  "embeddingModelConfigId":2
                                }
                                """))
                .andExpect(status().isBadRequest());

        verify(idempotencyApi).fail(
                71L,
                HttpStatus.BAD_REQUEST.value(),
                Map.of(
                        "type", "knowledge-base-invalid",
                        "title", "知识库参数无效",
                        "detail", "知识库名称冲突"));
    }

    /**
     * 创建开放请求认证上下文。
     *
     * @return 请求上下文
     */
    private OpenApiRequestContext context() {
        return new OpenApiRequestContext(
                7L,
                "hzg_platform",
                Set.of(
                        OpenApiScope.KNOWLEDGE_READ,
                        OpenApiScope.KNOWLEDGE_WRITE,
                        OpenApiScope.KNOWLEDGE_SEARCH,
                        OpenApiScope.KNOWLEDGE_CHAT),
                Set.of(),
                Set.of(9L),
                null);
    }

    /**
     * 创建知识库测试视图。
     *
     * @return 知识库视图
     */
    private KnowledgeBaseView knowledgeBase() {
        return new KnowledgeBaseView(
                9L,
                "制度库",
                "公司制度",
                2L,
                "ACTIVE",
                null,
                null,
                "IDLE",
                null);
    }

    /**
     * 创建文档测试视图。
     *
     * @return 文档视图
     */
    private DocumentView document() {
        return new DocumentView(
                15L,
                9L,
                "policy.md",
                "text/markdown",
                6L,
                "PENDING",
                null,
                null,
                false,
                null,
                "CHUNK",
                "LEGACY_DEFAULT",
                0,
                0,
                0,
                3,
                Instant.parse("2026-08-20T08:00:00Z"));
    }
}
