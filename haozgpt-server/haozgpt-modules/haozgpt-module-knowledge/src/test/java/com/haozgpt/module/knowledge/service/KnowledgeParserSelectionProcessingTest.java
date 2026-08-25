package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.document.Cl100kTokenCounter;
import com.haozgpt.module.knowledge.document.DocumentChunk;
import com.haozgpt.module.knowledge.document.DocumentChunkingRequest;
import com.haozgpt.module.knowledge.document.DocumentChunkingService;
import com.haozgpt.module.knowledge.document.DocumentParserAdapter.DocumentSource;
import com.haozgpt.module.knowledge.document.DocumentParserRouter;
import com.haozgpt.module.knowledge.document.DocumentParserRouter.DocumentParseResult;
import com.haozgpt.module.knowledge.document.DocumentParserRouter.ParserSelection;
import com.haozgpt.module.knowledge.document.ParsedBlock;
import com.haozgpt.module.knowledge.document.ParsedDocument;
import com.haozgpt.module.knowledge.document.StructuredDocumentChunker;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportBatchRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportFileRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository.KnowledgeJob;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.DocumentRecord;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class KnowledgeParserSelectionProcessingTest {

    private static final String MINERU_SNAPSHOT = """
            {"id":41,"name":"文档解析","serviceType":"MINERU",
             "providerCode":"GENERIC_HTTP","baseUrl":"https://parser.example.com",
             "configSchemaVersion":1,
             "config":{"parsePath":"/parse","maxResponseBytes":2048}}
            """;

    /**
     * 验证预览处理使用批次固定的 MinerU 选择而不是读取最新非敏感配置。
     */
    @Test
    void previewUsesPinnedMineruSelection() {
        KnowledgeImportRepository importRepository =
                mock(KnowledgeImportRepository.class);
        KnowledgeImportJobRepository jobRepository =
                mock(KnowledgeImportJobRepository.class);
        ObjectStorage objectStorage = mock(ObjectStorage.class);
        DocumentParserRouter parserRouter = mock(DocumentParserRouter.class);
        DocumentChunkingService chunkingService =
                mock(DocumentChunkingService.class);
        KnowledgeQaExtractor qaExtractor = mock(KnowledgeQaExtractor.class);
        KnowledgePreviewProcessor processor = new KnowledgePreviewProcessor(
                importRepository,
                jobRepository,
                objectStorage,
                parserRouter,
                chunkingService,
                qaExtractor,
                new Cl100kTokenCounter(),
                JsonMapper.builder().build());
        ImportJob job = previewJob();
        when(importRepository.findBatch(job.batchId()))
                .thenReturn(mineruBatch());
        when(importRepository.findFile(job.batchId(), job.fileId()))
                .thenReturn(Optional.of(importFile()));
        ParsedDocument document = parsedDocument();
        when(parserRouter.parse(any(DocumentSource.class), any(ParserSelection.class)))
                .thenReturn(new DocumentParseResult(document, false));
        when(chunkingService.chunk(
                        eq(document),
                        any(DocumentChunkingRequest.class)))
                .thenReturn(List.of(new DocumentChunk(
                        0,
                        "使用说明",
                        1,
                        "正文",
                        2)));

        processor.process(job, () -> true);

        ArgumentCaptor<ParserSelection> selectionCaptor =
                ArgumentCaptor.forClass(ParserSelection.class);
        verify(parserRouter).parse(
                any(DocumentSource.class),
                selectionCaptor.capture());
        ParserSelection selection = selectionCaptor.getValue();
        assertThat(selection.parserType()).isEqualTo("MINERU");
        assertThat(selection.serviceConfigurationId()).isEqualTo(41L);
        assertThat(selection.fallbackPolicy()).isEqualTo("LOCAL");
        assertThat(selection.snapshot().baseUrl())
                .isEqualTo("https://parser.example.com");
    }

    /**
     * 验证正式处理发生本地回退时记录文档回退事实。
     */
    @Test
    void documentMarksLocalFallbackApplied() {
        KnowledgeRepository repository = mock(KnowledgeRepository.class);
        ObjectStorage objectStorage = mock(ObjectStorage.class);
        DocumentParserRouter parserRouter = mock(DocumentParserRouter.class);
        KnowledgeIndexService indexService = mock(KnowledgeIndexService.class);
        KnowledgeDocumentProcessor processor = new KnowledgeDocumentProcessor(
                repository,
                objectStorage,
                parserRouter,
                new StructuredDocumentChunker(new Cl100kTokenCounter()),
                indexService,
                JsonMapper.builder().build());
        KnowledgeJob job = documentJob();
        when(repository.findDocument(41L)).thenReturn(new DocumentRecord(
                41L,
                7L,
                "guide.md",
                "MINIO",
                "knowledge",
                "knowledge/7/41/object",
                "text/markdown",
                32L,
                "hash",
                "PENDING",
                null,
                null,
                null,
                "CHUNK",
                "PARAGRAPH",
                0,
                0,
                Instant.now(),
                1,
                "MINERU",
                41L,
                "LOCAL",
                MINERU_SNAPSHOT,
                false));
        ParsedDocument document = parsedDocument();
        when(parserRouter.parse(any(DocumentSource.class), any(ParserSelection.class)))
                .thenReturn(new DocumentParseResult(document, true));

        processor.process(job, () -> true);

        verify(repository).markParserFallbackApplied(job, 41L);
        verify(repository).replaceChunks(
                eq(job),
                eq(41L),
                eq(3L),
                any());
    }

    /**
     * 创建固定的预览任务。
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
     * 创建固定的文档处理任务。
     *
     * @return 文档处理任务
     */
    private KnowledgeJob documentJob() {
        return new KnowledgeJob(
                9L,
                41L,
                "PROCESS_DOCUMENT",
                "RUNNING",
                "PARSING",
                3L,
                1,
                Instant.now(),
                Instant.now().plusSeconds(300),
                "worker-a",
                null,
                null);
    }

    /**
     * 创建使用 MinerU 固定快照的导入批次。
     *
     * @return 导入批次
     */
    private ImportBatchRecord mineruBatch() {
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
                now,
                "MINERU",
                41L,
                "LOCAL",
                MINERU_SNAPSHOT);
    }

    /**
     * 创建固定的暂存文件。
     *
     * @return 暂存文件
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

    /**
     * 创建固定解析结果。
     *
     * @return 解析文档
     */
    private ParsedDocument parsedDocument() {
        return new ParsedDocument(List.of(new ParsedBlock(
                "正文",
                "使用说明",
                1,
                com.haozgpt.module.knowledge.document.BlockType.PARAGRAPH)));
    }
}
