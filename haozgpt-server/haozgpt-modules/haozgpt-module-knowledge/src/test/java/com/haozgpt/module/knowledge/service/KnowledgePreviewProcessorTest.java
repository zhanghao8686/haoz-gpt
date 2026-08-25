package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.document.Cl100kTokenCounter;
import com.haozgpt.module.knowledge.document.DocumentChunk;
import com.haozgpt.module.knowledge.document.DocumentChunkingRequest;
import com.haozgpt.module.knowledge.document.DocumentChunkingService;
import com.haozgpt.module.knowledge.document.DocumentParserRouter;
import com.haozgpt.module.knowledge.document.DocumentTextExtractor;
import com.haozgpt.module.knowledge.document.LocalDocumentParserAdapter;
import com.haozgpt.module.knowledge.document.ParsedBlock;
import com.haozgpt.module.knowledge.document.ParsedDocument;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportBatchRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportFileRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.PreviewItemDraft;
import com.haozgpt.module.system.api.ExternalServiceConfigurationApi;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class KnowledgePreviewProcessorTest {

    private final KnowledgeImportRepository importRepository =
            mock(KnowledgeImportRepository.class);
    private final KnowledgeImportJobRepository jobRepository =
            mock(KnowledgeImportJobRepository.class);
    private final ObjectStorage objectStorage = mock(ObjectStorage.class);
    private final DocumentTextExtractor textExtractor = mock(DocumentTextExtractor.class);
    private final DocumentParserRouter parserRouter = new DocumentParserRouter(
            List.of(new LocalDocumentParserAdapter(textExtractor)),
            mock(ExternalServiceConfigurationApi.class));
    private final DocumentChunkingService chunkingService =
            mock(DocumentChunkingService.class);
    private final KnowledgeQaExtractor qaExtractor = mock(KnowledgeQaExtractor.class);
    private final KnowledgePreviewProcessor processor = new KnowledgePreviewProcessor(
            importRepository,
            jobRepository,
            objectStorage,
            parserRouter,
            chunkingService,
            qaExtractor,
            new Cl100kTokenCounter(),
            JsonMapper.builder().build());

    /**
     * 验证普通分块预览保留标题、页码和一基分片序号。
     */
    @Test
    void writesChunkPreviewWithSourceMetadata() {
        ImportJob job = previewJob();
        when(importRepository.findBatch(job.batchId())).thenReturn(chunkBatch());
        when(importRepository.findFile(job.batchId(), job.fileId()))
                .thenReturn(Optional.of(importFile()));
        when(objectStorage.open("knowledge", "knowledge-import/1/file"))
                .thenReturn(new ByteArrayInputStream(
                        "# 使用说明\n\n正文".getBytes(StandardCharsets.UTF_8)));
        ParsedDocument document = new ParsedDocument(List.of(new ParsedBlock(
                "正文",
                "使用说明",
                2,
                com.haozgpt.module.knowledge.document.BlockType.PARAGRAPH)));
        when(textExtractor.extract(eq("guide.md"), eq("text/markdown"), any()))
                .thenReturn(document);
        when(chunkingService.chunk(eq(document), any(DocumentChunkingRequest.class)))
                .thenReturn(List.of(new DocumentChunk(
                        0,
                        "使用说明",
                        2,
                        "正文",
                        2)));

        processor.process(job, () -> true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PreviewItemDraft>> items =
                ArgumentCaptor.forClass(List.class);
        verify(importRepository).savePreviewItems(eq(job), items.capture());
        assertThat(items.getValue()).singleElement().satisfies(item -> {
            assertThat(item.itemType()).isEqualTo("CHUNK");
            assertThat(item.itemNumber()).isEqualTo(1);
            assertThat(item.sourceChunkNumber()).isEqualTo(1);
            assertThat(item.headingPath()).isEqualTo("使用说明");
            assertThat(item.pageNumber()).isEqualTo(2);
            assertThat(item.content()).isEqualTo("正文");
            assertThat(item.validationStatus()).isEqualTo("VALID");
        });
        verify(importRepository).completePreviewFile(job, 1, 0);
        verify(jobRepository).complete(job);
    }

    /**
     * 验证旧预览代次只结束旧任务，不能读取文件或写入新预览。
     */
    @Test
    void discardsStaleGenerationBeforeReadingFile() {
        ImportJob job = previewJob();
        ImportBatchRecord batch = chunkBatch();
        when(importRepository.findBatch(job.batchId())).thenReturn(new ImportBatchRecord(
                batch.id(),
                batch.knowledgeBaseId(),
                batch.ownerId(),
                batch.status(),
                batch.processingMode(),
                batch.chunkStrategy(),
                batch.processingParameters(),
                batch.qaModelConfigId(),
                2L,
                batch.targetIndexVersion(),
                batch.errorSummary(),
                batch.expiresAt(),
                batch.confirmedAt(),
                batch.createdAt(),
                batch.updatedAt()));

        processor.process(job, () -> true);

        verify(jobRepository).discardStale(job);
        verify(importRepository, never()).findFile(any(Long.class), any(Long.class));
        verify(importRepository, never()).savePreviewItems(any(), any());
    }

    /**
     * 验证 QA 模型失败会写入带来源和请求标识的失败预览，批次不能误进入就绪。
     */
    @Test
    void keepsQaFailureAsPreviewItemAndFailsJob() {
        ImportJob job = previewJob();
        when(importRepository.findBatch(job.batchId())).thenReturn(qaBatch());
        when(importRepository.findFile(job.batchId(), job.fileId()))
                .thenReturn(Optional.of(importFile()));
        when(objectStorage.open("knowledge", "knowledge-import/1/file"))
                .thenReturn(new ByteArrayInputStream("正文".getBytes(StandardCharsets.UTF_8)));
        ParsedDocument document = new ParsedDocument(List.of(new ParsedBlock(
                "来源正文",
                "产品 > 限制",
                3,
                com.haozgpt.module.knowledge.document.BlockType.PARAGRAPH)));
        when(textExtractor.extract(eq("guide.md"), eq("text/markdown"), any()))
                .thenReturn(document);
        when(chunkingService.chunk(eq(document), any(DocumentChunkingRequest.class)))
                .thenReturn(List.of(new DocumentChunk(
                        0,
                        "产品 > 限制",
                        3,
                        "来源正文",
                        4)));
        when(qaExtractor.extract(9L, "来源正文"))
                .thenThrow(new KnowledgeQaExtractor.QaExtractionException(
                        "qa-request-1",
                        new IllegalStateException("供应商原始错误")));

        processor.process(job, () -> true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PreviewItemDraft>> items =
                ArgumentCaptor.forClass(List.class);
        verify(importRepository).savePreviewItems(eq(job), items.capture());
        assertThat(items.getValue()).singleElement().satisfies(item -> {
            assertThat(item.itemType()).isEqualTo("QA");
            assertThat(item.sourceChunkNumber()).isEqualTo(1);
            assertThat(item.headingPath()).isEqualTo("产品 > 限制");
            assertThat(item.pageNumber()).isEqualTo(3);
            assertThat(item.sourceExcerpt()).isEqualTo("来源正文");
            assertThat(item.validationStatus()).isEqualTo("FAILED");
            assertThat(item.errorSummary())
                    .contains("qa-request-1")
                    .doesNotContain("供应商原始错误");
        });
        verify(importRepository)
                .failPreviewFile(job, "QA_EXTRACTING", "部分问答对提取失败");
        verify(jobRepository)
                .fail(job, "QA_EXTRACTING", "部分问答对提取失败");
        verify(importRepository, never()).completePreviewFile(any(), any(Integer.class), any(Integer.class));
        verify(jobRepository, never()).complete(any());
    }

    /**
     * 验证有效 QA 预览同时保存完整来源正文和限制长度的来源摘要。
     */
    @Test
    void keepsFullSourceContentForValidQaPreview() {
        ImportJob job = previewJob();
        when(importRepository.findBatch(job.batchId())).thenReturn(qaBatch());
        when(importRepository.findFile(job.batchId(), job.fileId()))
                .thenReturn(Optional.of(importFile()));
        when(objectStorage.open("knowledge", "knowledge-import/1/file"))
                .thenReturn(new ByteArrayInputStream("正文".getBytes(StandardCharsets.UTF_8)));
        String sourceContent = "来源正文".repeat(600);
        ParsedDocument document = new ParsedDocument(List.of(new ParsedBlock(
                sourceContent,
                "产品 > 限制",
                3,
                com.haozgpt.module.knowledge.document.BlockType.PARAGRAPH)));
        when(textExtractor.extract(eq("guide.md"), eq("text/markdown"), any()))
                .thenReturn(document);
        when(chunkingService.chunk(eq(document), any(DocumentChunkingRequest.class)))
                .thenReturn(List.of(new DocumentChunk(
                        0,
                        "产品 > 限制",
                        3,
                        sourceContent,
                        1200)));
        when(qaExtractor.extract(9L, sourceContent))
                .thenReturn(new KnowledgeQaExtractor.ExtractionResult(
                        List.of(new KnowledgeQaExtractor.QaPair(
                                "最多可以上传多少文件？",
                                "当前批次最多上传 20 份文件。")),
                        0,
                        "qa-request-2"));

        processor.process(job, () -> true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PreviewItemDraft>> items =
                ArgumentCaptor.forClass(List.class);
        verify(importRepository).savePreviewItems(eq(job), items.capture());
        assertThat(items.getValue()).singleElement().satisfies(item -> {
            assertThat(item.content()).isEqualTo(sourceContent);
            assertThat(item.sourceExcerpt())
                    .hasSize(2000)
                    .isEqualTo(sourceContent.substring(0, 2000));
            assertThat(item.question()).isEqualTo("最多可以上传多少文件？");
            assertThat(item.answer()).isEqualTo("当前批次最多上传 20 份文件。");
            assertThat(item.validationStatus()).isEqualTo("VALID");
        });
        verify(importRepository).completePreviewFile(job, 1, 1);
        verify(jobRepository).complete(job);
    }

    /**
     * 创建当前代次的预览任务。
     *
     * @return 预览任务
     */
    private ImportJob previewJob() {
        return new ImportJob(
                11L,
                1L,
                2L,
                1L,
                "PREVIEW",
                "RUNNING",
                "VALIDATING",
                1,
                Instant.now(),
                Instant.now().plusSeconds(300),
                "worker-a",
                null);
    }

    /**
     * 创建普通分块批次。
     *
     * @return 批次记录
     */
    private ImportBatchRecord chunkBatch() {
        Instant now = Instant.now();
        return new ImportBatchRecord(
                1L,
                7L,
                3L,
                "PREVIEWING",
                "CHUNK",
                "PARAGRAPH",
                """
                {"maxTokens":800,"overlapTokens":80,"delimiters":[]}
                """,
                null,
                1L,
                null,
                null,
                now.plusSeconds(3600),
                null,
                now,
                now);
    }

    /**
     * 创建问答提取批次。
     *
     * @return 批次记录
     */
    private ImportBatchRecord qaBatch() {
        ImportBatchRecord batch = chunkBatch();
        return new ImportBatchRecord(
                batch.id(),
                batch.knowledgeBaseId(),
                batch.ownerId(),
                batch.status(),
                "QA",
                batch.chunkStrategy(),
                batch.processingParameters(),
                9L,
                batch.previewGeneration(),
                batch.targetIndexVersion(),
                batch.errorSummary(),
                batch.expiresAt(),
                batch.confirmedAt(),
                batch.createdAt(),
                batch.updatedAt());
    }

    /**
     * 创建暂存文件记录。
     *
     * @return 文件记录
     */
    private ImportFileRecord importFile() {
        return new ImportFileRecord(
                2L,
                1L,
                1,
                "guide.md",
                "MINIO",
                "knowledge",
                "knowledge-import/1/file",
                "text/markdown",
                16L,
                "hash",
                "VALID",
                "PENDING",
                0L,
                0,
                0,
                null,
                null,
                Instant.now());
    }
}
