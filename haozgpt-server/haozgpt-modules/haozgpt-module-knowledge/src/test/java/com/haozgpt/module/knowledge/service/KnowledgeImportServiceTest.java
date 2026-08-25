package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportBatchRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportFileRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.PreviewItemRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.PreviewPage;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.KnowledgeBaseRecord;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.api.ExternalServiceConfigurationApi;
import com.haozgpt.module.system.api.ExternalServiceConfigurationSnapshot;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.storage.core.exception.ObjectStorageErrorCode;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import com.haozgpt.web.error.HaozGptProblemException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;

class KnowledgeImportServiceTest {

    private static final long BATCH_ID = 11L;
    private static final long KNOWLEDGE_BASE_ID = 7L;
    private static final long OWNER_ID = 17L;
    private static final Instant NOW = Instant.parse("2026-08-19T08:00:00Z");

    private final KnowledgeImportRepository importRepository =
            org.mockito.Mockito.mock(KnowledgeImportRepository.class);
    private final KnowledgeRepository knowledgeRepository =
            org.mockito.Mockito.mock(KnowledgeRepository.class);
    private final ObjectStorage objectStorage =
            org.mockito.Mockito.mock(ObjectStorage.class);
    private final CurrentAdministratorApi currentAdministratorApi =
            org.mockito.Mockito.mock(CurrentAdministratorApi.class);
    private final ModelRuntimeConfigurationService modelConfigurationService =
            org.mockito.Mockito.mock(ModelRuntimeConfigurationService.class);
    private final ExternalServiceConfigurationApi externalServiceConfigurationApi =
            org.mockito.Mockito.mock(ExternalServiceConfigurationApi.class);
    private final KnowledgeImportService service = new KnowledgeImportService(
            importRepository,
            knowledgeRepository,
            objectStorage,
            new DocumentUploadValidator(),
            currentAdministratorApi,
            modelConfigurationService,
            externalServiceConfigurationApi,
            JsonMapper.builder().build(),
            24);

    /**
     * 验证归档知识库不能创建导入批次。
     */
    @Test
    void rejectsImportForArchivedKnowledgeBase() {
        when(knowledgeRepository.findKnowledgeBase(KNOWLEDGE_BASE_ID))
                .thenReturn(Optional.of(knowledgeBase("ARCHIVED")));

        assertThatThrownBy(() -> service.createBatch(KNOWLEDGE_BASE_ID))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception -> {
                    assertThat(exception.status().value()).isEqualTo(404);
                    assertThat(exception.type()).isEqualTo("knowledge-import-not-found");
                    assertThat(exception.getMessage()).isEqualTo("知识库不存在或已归档");
                });

        verify(importRepository, never())
                .createBatch(anyLong(), anyLong(), any(Instant.class));
        verifyNoInteractions(currentAdministratorApi, objectStorage);
    }

    /**
     * 验证多文件校验一次返回每个非法文件及其原因，并且不上传任何对象。
     */
    @Test
    void aggregatesValidationErrorsBeforeUploadingAnyFile() {
        stubOwnedBatch(batch("DRAFT", futureExpiry(), 0L));
        MockMultipartFile unsupported = new MockMultipartFile(
                "files",
                "unsafe.exe",
                "application/octet-stream",
                new byte[] {1});
        MockMultipartFile emptyPdf = new MockMultipartFile(
                "files",
                "empty.pdf",
                "application/pdf",
                new byte[0]);

        assertThatThrownBy(() -> service.addFiles(
                        BATCH_ID,
                        List.of(unsupported, emptyPdf)))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception -> {
                    assertThat(exception.type()).isEqualTo("invalid-knowledge-import");
                    assertThat(exception.getMessage())
                            .contains("unsafe.exe：仅支持 MD、TXT、PDF 和 DOCX 文件")
                            .contains("empty.pdf：文件不能为空");
                });

        verifyNoInteractions(objectStorage);
        verify(importRepository, never()).findFiles(BATCH_ID);
        verify(importRepository, never()).insertFile(
                anyLong(),
                anyInt(),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyLong(),
                anyString());
    }

    /**
     * 验证第二份文件上传失败时回滚本次请求已保存的第一份文件。
     */
    @Test
    void rollsBackStoredFilesWhenLaterUploadFails() {
        stubOwnedBatch(batch("DRAFT", futureExpiry(), 0L));
        when(importRepository.findFiles(BATCH_ID)).thenReturn(List.of());
        AtomicInteger saveCount = new AtomicInteger();
        AtomicReference<String> firstObjectKey = new AtomicReference<>();
        when(objectStorage.save(anyString(), any(InputStream.class), anyLong(), anyString()))
                .thenAnswer(invocation -> {
                    if (saveCount.incrementAndGet() == 2) {
                        throw new ObjectStorageException(
                                ObjectStorageErrorCode.UNAVAILABLE,
                                "对象存储不可用");
                    }
                    String objectKey = invocation.getArgument(0);
                    InputStream inputStream = invocation.getArgument(1);
                    long contentLength = invocation.getArgument(2);
                    String contentType = invocation.getArgument(3);
                    inputStream.readAllBytes();
                    firstObjectKey.set(objectKey);
                    return new StoredObject(
                            StorageType.MINIO,
                            "knowledge",
                            objectKey,
                            contentType,
                            contentLength,
                            "etag-1");
                });
        when(importRepository.insertFile(
                        anyLong(),
                        anyInt(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyLong(),
                        anyString()))
                .thenReturn(101L);
        when(importRepository.findFile(BATCH_ID, 101L))
                .thenAnswer(invocation -> Optional.of(importFile(
                        101L,
                        1,
                        "first.md",
                        firstObjectKey.get())));
        when(importRepository.deleteFile(BATCH_ID, 101L)).thenReturn(true);

        assertThatThrownBy(() -> service.addFiles(
                        BATCH_ID,
                        List.of(markdown("first.md"), markdown("second.md"))))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception -> {
                    assertThat(exception.status().value()).isEqualTo(503);
                    assertThat(exception.type())
                            .isEqualTo("knowledge-import-storage-unavailable");
                });

        verify(objectStorage, times(2))
                .save(anyString(), any(InputStream.class), anyLong(), anyString());
        verify(objectStorage).delete("knowledge", firstObjectKey.get());
        verify(importRepository).deleteFile(BATCH_ID, 101L);
    }

    /**
     * 验证 QA 参数只接受对话模型并持久化规范化参数。
     */
    @Test
    void savesQaParametersWithEnabledChatModel() {
        ImportBatchRecord initial = batch("DRAFT", futureExpiry(), 0L);
        ImportBatchRecord updated = new ImportBatchRecord(
                BATCH_ID,
                KNOWLEDGE_BASE_ID,
                OWNER_ID,
                "CONFIGURED",
                "QA",
                "DELIMITER",
                "{\"maxTokens\":600,\"overlapTokens\":60,\"delimiters\":[\"。\",\".\"]}",
                9L,
                1L,
                null,
                null,
                futureExpiry(),
                null,
                NOW,
                NOW.plusSeconds(10));
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(OWNER_ID);
        when(importRepository.findOwnedBatch(BATCH_ID, OWNER_ID))
                .thenReturn(Optional.of(initial))
                .thenReturn(Optional.of(updated));
        when(importRepository.findFiles(BATCH_ID)).thenReturn(List.of());
        when(modelConfigurationService.resolve(9L)).thenReturn(model(9L, "CHAT"));

        var result = service.saveParameters(
                BATCH_ID,
                new KnowledgeImportService.ImportParametersCommand(
                        "qa",
                        "delimiter",
                        600,
                        60,
                        "。|.",
                        9L));

        ArgumentCaptor<String> parametersCaptor = ArgumentCaptor.forClass(String.class);
        verify(importRepository).updateParameters(
                eq(BATCH_ID),
                eq("QA"),
                eq("DELIMITER"),
                parametersCaptor.capture(),
                eq(9L));
        assertThat(parametersCaptor.getValue())
                .contains("\"maxTokens\":600")
                .contains("\"overlapTokens\":60")
                .contains("\"delimiters\":[\"。\",\".\"]");
        assertThat(result.processingMode()).isEqualTo("QA");
        assertThat(result.qaModelConfigId()).isEqualTo(9L);
    }

    /**
     * 验证 MinerU 选择保存固定非敏感快照和回退策略。
     */
    @Test
    void savesPinnedMineruParserSelectionWithoutCredential() {
        ImportBatchRecord initial = batch("DRAFT", futureExpiry(), 0L);
        ExternalServiceConfigurationSnapshot snapshot =
                new ExternalServiceConfigurationSnapshot(
                        41L,
                        "文档解析",
                        "MINERU",
                        "GENERIC_HTTP",
                        "https://parser.example.com",
                        1,
                        Map.of(
                                "parsePath", "/parse",
                                "maxResponseBytes", 2048));
        ImportBatchRecord updated = new ImportBatchRecord(
                BATCH_ID,
                KNOWLEDGE_BASE_ID,
                OWNER_ID,
                "CONFIGURED",
                "CHUNK",
                "PARAGRAPH",
                "{\"maxTokens\":600,\"overlapTokens\":60,\"delimiters\":[]}",
                null,
                1L,
                null,
                null,
                futureExpiry(),
                null,
                NOW,
                NOW.plusSeconds(10),
                "MINERU",
                41L,
                "LOCAL",
                """
                {"id":41,"name":"文档解析","serviceType":"MINERU",
                 "providerCode":"GENERIC_HTTP","baseUrl":"https://parser.example.com",
                 "configSchemaVersion":1,
                 "config":{"parsePath":"/parse","maxResponseBytes":2048}}
                """);
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(OWNER_ID);
        when(importRepository.findOwnedBatch(BATCH_ID, OWNER_ID))
                .thenReturn(Optional.of(initial))
                .thenReturn(Optional.of(updated));
        when(importRepository.findFiles(BATCH_ID)).thenReturn(List.of());
        when(externalServiceConfigurationApi.snapshot(41L, "MINERU"))
                .thenReturn(snapshot);

        var result = service.saveParameters(
                BATCH_ID,
                new KnowledgeImportService.ImportParametersCommand(
                        "CHUNK",
                        "PARAGRAPH",
                        600,
                        60,
                        "",
                        null,
                        "MINERU",
                        41L,
                        "LOCAL"));

        ArgumentCaptor<String> snapshotCaptor = ArgumentCaptor.forClass(String.class);
        verify(importRepository).updateParameters(
                eq(BATCH_ID),
                eq("CHUNK"),
                eq("PARAGRAPH"),
                anyString(),
                eq(null),
                eq("MINERU"),
                eq(41L),
                eq("LOCAL"),
                snapshotCaptor.capture());
        assertThat(snapshotCaptor.getValue())
                .contains("\"providerCode\":\"GENERIC_HTTP\"")
                .contains("\"baseUrl\":\"https://parser.example.com\"")
                .doesNotContainIgnoringCase("credential")
                .doesNotContain("secret");
        assertThat(result.parserType()).isEqualTo("MINERU");
        assertThat(result.parserServiceConfigId()).isEqualTo(41L);
        assertThat(result.parserFallbackPolicy()).isEqualTo("LOCAL");
    }

    /**
     * 验证 QA 模式缺少模型时在访问模型服务前失败。
     */
    @Test
    void rejectsQaParametersWithoutModel() {
        stubOwnedBatch(batch("DRAFT", futureExpiry(), 0L));

        assertThatThrownBy(() -> service.saveParameters(
                        BATCH_ID,
                        new KnowledgeImportService.ImportParametersCommand(
                                "QA",
                                "PARAGRAPH",
                                800,
                                80,
                                null,
                                null)))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception -> {
                    assertThat(exception.type()).isEqualTo("invalid-knowledge-import");
                    assertThat(exception.getMessage()).isEqualTo("问答对提取必须配置对话模型");
                });

        verifyNoInteractions(modelConfigurationService);
        verify(importRepository, never()).updateParameters(
                anyLong(),
                anyString(),
                anyString(),
                anyString(),
                org.mockito.ArgumentMatchers.nullable(Long.class));
    }

    /**
     * 验证 QA 模式拒绝 Embedding 等非对话模型。
     */
    @Test
    void rejectsQaParametersWithNonChatModel() {
        stubOwnedBatch(batch("DRAFT", futureExpiry(), 0L));
        when(modelConfigurationService.resolve(9L)).thenReturn(model(9L, "EMBEDDING"));

        assertThatThrownBy(() -> service.saveParameters(
                        BATCH_ID,
                        new KnowledgeImportService.ImportParametersCommand(
                                "QA",
                                "PARAGRAPH",
                                800,
                                80,
                                null,
                                9L)))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception -> {
                    assertThat(exception.type()).isEqualTo("invalid-knowledge-import");
                    assertThat(exception.getMessage()).isEqualTo("问答对提取只能使用对话模型");
                });

        verify(importRepository, never()).updateParameters(
                anyLong(),
                anyString(),
                anyString(),
                anyString(),
                org.mockito.ArgumentMatchers.nullable(Long.class));
    }

    /**
     * 验证页码、每页数量下界和 100 条上界。
     *
     * @param page 页码
     * @param size 每页数量
     */
    @ParameterizedTest
    @CsvSource({
        "0, 20",
        "-1, 20",
        "1, 0",
        "1, -1",
        "1, 101"
    })
    void rejectsInvalidPreviewPagination(int page, int size) {
        stubOwnedBatch(batch("READY", futureExpiry(), 3L));

        assertThatThrownBy(() -> service.getPreview(BATCH_ID, null, page, size))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception -> {
                    assertThat(exception.type()).isEqualTo("invalid-knowledge-import");
                    assertThat(exception.getMessage()).isEqualTo("预览页码或每页数量不合法");
                });

        verify(importRepository, never()).findPreview(
                anyLong(),
                org.mockito.ArgumentMatchers.nullable(Long.class),
                anyLong(),
                anyInt(),
                anyInt());
    }

    /**
     * 验证最大分页大小可以返回来源字段、代次和批次状态。
     */
    @Test
    void returnsPreviewAtMaximumPageSize() {
        stubOwnedBatch(batch("READY", futureExpiry(), 3L));
        when(importRepository.findPreview(BATCH_ID, 21L, 3L, 1, 100))
                .thenReturn(new PreviewPage(
                        List.of(new PreviewItemRecord(
                                31L,
                                BATCH_ID,
                                21L,
                                3L,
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
                        1L,
                        1,
                        100));
        when(importRepository.findFile(BATCH_ID, 21L))
                .thenReturn(Optional.of(importFile(21L, 1, "guide.md", "object-1")));

        var result = service.getPreview(BATCH_ID, 21L, 1, 100);

        assertThat(result.total()).isEqualTo(1L);
        assertThat(result.size()).isEqualTo(100);
        assertThat(result.generation()).isEqualTo(3L);
        assertThat(result.batchStatus()).isEqualTo("READY");
        assertThat(result.items()).singleElement().satisfies(item -> {
            assertThat(item.itemType()).isEqualTo("QA");
            assertThat(item.sourceChunkNumber()).isEqualTo(4);
            assertThat(item.headingPath()).isEqualTo("产品 > 安装");
            assertThat(item.pageNumber()).isEqualTo(8);
            assertThat(item.sourceExcerpt()).isEqualTo("运行安装脚本");
        });
    }

    /**
     * 验证过期批次返回设计约定的稳定错误类型。
     */
    @Test
    void returnsStableExpiredProblemType() {
        stubOwnedBatch(batch("DRAFT", Instant.EPOCH, 0L));

        assertThatThrownBy(() -> service.startPreview(BATCH_ID))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception -> {
                    assertThat(exception.status().value()).isEqualTo(409);
                    assertThat(exception.type()).isEqualTo("knowledge-import-expired");
                    assertThat(exception.getMessage()).isEqualTo("导入批次已经过期");
                });
    }

    /**
     * 验证不允许修改的批次返回设计约定的状态冲突类型。
     */
    @Test
    void returnsStableStateConflictProblemType() {
        stubOwnedBatch(batch("PREVIEWING", futureExpiry(), 3L));

        assertThatThrownBy(() -> service.startPreview(BATCH_ID))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception -> {
                    assertThat(exception.status().value()).isEqualTo(409);
                    assertThat(exception.type())
                            .isEqualTo("knowledge-import-state-conflict");
                    assertThat(exception.getMessage()).isEqualTo("当前批次状态不允许修改");
                });
    }

    /**
     * 验证尚未生成预览的批次不能返回伪装成有效结果的空分页。
     */
    @Test
    void rejectsPreviewBeforeItIsReady() {
        stubOwnedBatch(batch("DRAFT", futureExpiry(), 0L));
        when(importRepository.findPreview(BATCH_ID, null, 0L, 1, 20))
                .thenReturn(new PreviewPage(List.of(), 0L, 1, 20));

        assertThatThrownBy(() -> service.getPreview(BATCH_ID, null, 1, 20))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception -> {
                    assertThat(exception.status().value()).isEqualTo(409);
                    assertThat(exception.type()).isEqualTo("knowledge-preview-not-ready");
                });
    }

    /**
     * 为当前管理员固定返回一个批次。
     *
     * @param batch 批次记录
     */
    private void stubOwnedBatch(ImportBatchRecord batch) {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(OWNER_ID);
        when(importRepository.findOwnedBatch(BATCH_ID, OWNER_ID))
                .thenReturn(Optional.of(batch));
    }

    /**
     * 返回不会受测试执行日期影响的未来过期时间。
     *
     * @return 一小时后的时间
     */
    private Instant futureExpiry() {
        return Instant.now().plusSeconds(3600);
    }

    /**
     * 创建固定的导入批次记录。
     *
     * @param status 批次状态
     * @param expiresAt 过期时间
     * @param previewGeneration 预览代次
     * @return 批次记录
     */
    private ImportBatchRecord batch(
            String status,
            Instant expiresAt,
            long previewGeneration) {
        return new ImportBatchRecord(
                BATCH_ID,
                KNOWLEDGE_BASE_ID,
                OWNER_ID,
                status,
                "CHUNK",
                "PARAGRAPH",
                "{\"maxTokens\":800,\"overlapTokens\":80,\"delimiters\":[]}",
                null,
                previewGeneration,
                null,
                null,
                expiresAt,
                null,
                NOW,
                NOW);
    }

    /**
     * 创建固定的暂存文件记录。
     *
     * @param fileId 文件主键
     * @param fileOrder 文件顺序
     * @param fileName 文件名
     * @param objectKey 对象键
     * @return 暂存文件记录
     */
    private ImportFileRecord importFile(
            long fileId,
            int fileOrder,
            String fileName,
            String objectKey) {
        return new ImportFileRecord(
                fileId,
                BATCH_ID,
                fileOrder,
                fileName,
                StorageType.MINIO.name(),
                "knowledge",
                objectKey,
                "text/markdown",
                8L,
                "hash-" + fileId,
                "VALID",
                "PENDING",
                0L,
                0,
                0,
                null,
                null,
                NOW);
    }

    /**
     * 创建固定状态的知识库记录。
     *
     * @param status 知识库状态
     * @return 知识库记录
     */
    private KnowledgeBaseRecord knowledgeBase(String status) {
        return new KnowledgeBaseRecord(
                KNOWLEDGE_BASE_ID,
                "产品知识",
                "产品文档",
                3L,
                status,
                null,
                null,
                "IDLE",
                null);
    }

    /**
     * 创建固定能力的模型运行配置。
     *
     * @param modelConfigId 模型主键
     * @param capability 模型能力
     * @return 模型运行配置
     */
    private ModelRuntimeConfiguration model(long modelConfigId, String capability) {
        return new ModelRuntimeConfiguration(
                modelConfigId,
                "OPENAI_COMPATIBLE",
                capability,
                "http://localhost",
                "test-key",
                "test-model",
                null,
                null,
                Map.of());
    }

    /**
     * 创建一份合法 Markdown 上传文件。
     *
     * @param fileName 文件名
     * @return 上传文件
     */
    private MockMultipartFile markdown(String fileName) {
        return new MockMultipartFile(
                "files",
                fileName,
                "text/markdown",
                "# Guide".getBytes(StandardCharsets.UTF_8));
    }
}
