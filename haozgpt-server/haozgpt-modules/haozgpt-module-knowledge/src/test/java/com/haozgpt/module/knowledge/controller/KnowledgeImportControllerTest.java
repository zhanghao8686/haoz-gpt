package com.haozgpt.module.knowledge.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.knowledge.service.KnowledgeImportService;
import com.haozgpt.module.knowledge.service.KnowledgeImportService.ImportBatchView;
import com.haozgpt.module.knowledge.service.KnowledgeImportService.ImportFileView;
import com.haozgpt.module.knowledge.service.KnowledgeImportService.ImportParametersCommand;
import com.haozgpt.module.knowledge.service.KnowledgeImportService.PreviewItemView;
import com.haozgpt.module.knowledge.service.KnowledgeImportService.PreviewPageView;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.error.HaozGptProblemException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class KnowledgeImportControllerTest {

    private static final long BATCH_ID = 11L;
    private static final long KNOWLEDGE_BASE_ID = 7L;

    @Mock
    private KnowledgeImportService service;

    private MockMvc mockMvc;

    /**
     * 创建只包含知识导入接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new KnowledgeImportController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证创建和恢复接口返回可恢复的批次与文件契约。
     */
    @Test
    void createsAndRestoresImportBatch() throws Exception {
        when(service.createBatch(KNOWLEDGE_BASE_ID)).thenReturn(batchView());
        when(service.getBatch(BATCH_ID)).thenReturn(batchView());

        mockMvc.perform(post(
                                "/api/admin/v1/knowledge-bases/{knowledgeBaseId}/import-batches",
                                KNOWLEDGE_BASE_ID))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(BATCH_ID))
                .andExpect(jsonPath("$.knowledgeBaseId").value(KNOWLEDGE_BASE_ID))
                .andExpect(jsonPath("$.status").value("CONFIGURED"))
                .andExpect(jsonPath("$.processingMode").value("QA"))
                .andExpect(jsonPath("$.chunkStrategy").value("DELIMITER"))
                .andExpect(jsonPath("$.delimiters[0]").value("。"))
                .andExpect(jsonPath("$.qaModelConfigId").value(9))
                .andExpect(jsonPath("$.files[0].fileName").value("guide.md"))
                .andExpect(jsonPath("$.files[0].previewItemCount").value(2));

        mockMvc.perform(get(
                                "/api/admin/v1/knowledge-import-batches/{batchId}",
                                BATCH_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previewGeneration").value(3))
                .andExpect(jsonPath("$.files[0].validationStatus").value("VALID"));
    }

    /**
     * 验证多文件上传使用同名 multipart 部件并完整转交服务层。
     */
    @Test
    void uploadsMultipleFilesThroughMultipartContract() throws Exception {
        MockMultipartFile markdown = new MockMultipartFile(
                "files",
                "guide.md",
                "text/markdown",
                "# Guide".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile text = new MockMultipartFile(
                "files",
                "faq.txt",
                "text/plain",
                "FAQ".getBytes(StandardCharsets.UTF_8));
        when(service.addFiles(eq(BATCH_ID), any())).thenReturn(batchView());

        mockMvc.perform(multipart(
                                "/api/admin/v1/knowledge-import-batches/{batchId}/files",
                                BATCH_ID)
                        .file(markdown)
                        .file(text))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(BATCH_ID));

        verify(service).addFiles(eq(BATCH_ID), argThat(files ->
                files.size() == 2
                        && "guide.md".equals(files.get(0).getOriginalFilename())
                        && "faq.txt".equals(files.get(1).getOriginalFilename())));
    }

    /**
     * 验证参数接口完整映射 QA 模型和字面分隔符。
     */
    @Test
    void savesQaParametersThroughJsonContract() throws Exception {
        when(service.saveParameters(eq(BATCH_ID), any())).thenReturn(batchView());

        mockMvc.perform(put(
                                "/api/admin/v1/knowledge-import-batches/{batchId}/parameters",
                                BATCH_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "processingMode":"QA",
                                  "chunkStrategy":"DELIMITER",
                                  "maxTokens":600,
                                  "overlapTokens":60,
                                  "delimiterText":"。|.",
                                  "qaModelConfigId":9
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processingMode").value("QA"));

        ArgumentCaptor<ImportParametersCommand> commandCaptor =
                ArgumentCaptor.forClass(ImportParametersCommand.class);
        verify(service).saveParameters(eq(BATCH_ID), commandCaptor.capture());
        ImportParametersCommand command = commandCaptor.getValue();
        assertThat(command.processingMode()).isEqualTo("QA");
        assertThat(command.chunkStrategy()).isEqualTo("DELIMITER");
        assertThat(command.maxTokens()).isEqualTo(600);
        assertThat(command.overlapTokens()).isEqualTo(60);
        assertThat(command.delimiterText()).isEqualTo("。|.");
        assertThat(command.qaModelConfigId()).isEqualTo(9L);
    }

    /**
     * 验证 Bean Validation 在服务调用前拒绝非法参数。
     */
    @Test
    void rejectsInvalidParameterBodyBeforeCallingService() throws Exception {
        mockMvc.perform(put(
                                "/api/admin/v1/knowledge-import-batches/{batchId}/parameters",
                                BATCH_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {
                                  "processingMode":"",
                                  "chunkStrategy":"LENGTH",
                                  "maxTokens":0,
                                  "overlapTokens":0
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type")
                        .value("urn:haozgpt:problem:validation-failed"))
                .andExpect(jsonPath("$.title").value("请求参数校验失败"));

        verify(service, never()).saveParameters(eq(BATCH_ID), any());
    }

    /**
     * 验证启动预览和分页读取接口返回来源字段及分页元数据。
     */
    @Test
    void startsAndReadsPagedPreview() throws Exception {
        when(service.startPreview(BATCH_ID)).thenReturn(batchView());
        when(service.getPreview(BATCH_ID, 21L, 2, 50)).thenReturn(previewPageView());

        mockMvc.perform(post(
                                "/api/admin/v1/knowledge-import-batches/{batchId}/preview",
                                BATCH_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(BATCH_ID));

        mockMvc.perform(get(
                                "/api/admin/v1/knowledge-import-batches/{batchId}/preview",
                                BATCH_ID)
                        .param("fileId", "21")
                        .param("page", "2")
                        .param("size", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(51))
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(50))
                .andExpect(jsonPath("$.generation").value(3))
                .andExpect(jsonPath("$.batchStatus").value("READY"))
                .andExpect(jsonPath("$.items[0].itemType").value("QA"))
                .andExpect(jsonPath("$.items[0].sourceChunkNumber").value(4))
                .andExpect(jsonPath("$.items[0].headingPath").value("产品 > 安装"))
                .andExpect(jsonPath("$.items[0].pageNumber").value(8))
                .andExpect(jsonPath("$.items[0].question").value("如何安装？"))
                .andExpect(jsonPath("$.items[0].sourceExcerpt").value("运行安装脚本"));
    }

    /**
     * 验证移除文件和放弃批次接口都返回 204。
     */
    @Test
    void removesFileAndAbandonsBatch() throws Exception {
        mockMvc.perform(delete(
                                "/api/admin/v1/knowledge-import-batches/{batchId}/files/{fileId}",
                                BATCH_ID,
                                21L))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete(
                                "/api/admin/v1/knowledge-import-batches/{batchId}",
                                BATCH_ID))
                .andExpect(status().isNoContent());

        verify(service).removeFile(BATCH_ID, 21L);
        verify(service).abandonBatch(BATCH_ID);
    }

    /**
     * 验证业务错误通过接口保持稳定 Problem Details 类型。
     */
    @Test
    void returnsStableProblemDetailsForExpiredBatch() throws Exception {
        when(service.startPreview(BATCH_ID)).thenThrow(new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "knowledge-import-expired",
                "知识导入批次已过期",
                "导入批次已经过期"));

        mockMvc.perform(post(
                                "/api/admin/v1/knowledge-import-batches/{batchId}/preview",
                                BATCH_ID))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type")
                        .value("urn:haozgpt:problem:knowledge-import-expired"))
                .andExpect(jsonPath("$.title").value("知识导入批次已过期"))
                .andExpect(jsonPath("$.detail").value("导入批次已经过期"));
    }

    /**
     * 验证控制器和所有公开接口都声明 springdoc 注解。
     */
    @Test
    void declaresSpringdocAnnotations() {
        assertThat(KnowledgeImportController.class.isAnnotationPresent(Tag.class)).isTrue();
        for (var method : KnowledgeImportController.class.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                assertThat(method.isAnnotationPresent(Operation.class))
                        .as("公开接口 %s 应声明 @Operation", method.getName())
                        .isTrue();
            }
        }
    }

    /**
     * 创建固定的批次接口视图。
     *
     * @return 批次视图
     */
    private ImportBatchView batchView() {
        Instant now = Instant.parse("2026-08-19T08:00:00Z");
        return new ImportBatchView(
                BATCH_ID,
                KNOWLEDGE_BASE_ID,
                "CONFIGURED",
                "QA",
                "DELIMITER",
                600,
                60,
                List.of("。", "."),
                9L,
                3L,
                null,
                now.plusSeconds(3600),
                now,
                now.plusSeconds(10),
                List.of(new ImportFileView(
                        21L,
                        1,
                        "guide.md",
                        "text/markdown",
                        128L,
                        "hash-1",
                        "VALID",
                        "SUCCEEDED",
                        3L,
                        2,
                        2,
                        null,
                        now.plusSeconds(10))));
    }

    /**
     * 创建固定的 QA 预览分页视图。
     *
     * @return 预览分页视图
     */
    private PreviewPageView previewPageView() {
        return new PreviewPageView(
                List.of(new PreviewItemView(
                        31L,
                        21L,
                        "QA",
                        5,
                        4,
                        "产品 > 安装",
                        8,
                        36,
                        null,
                        "如何安装？",
                        "运行安装脚本。",
                        "运行安装脚本",
                        "VALID",
                        null)),
                51L,
                2,
                50,
                3L,
                "READY");
    }
}
