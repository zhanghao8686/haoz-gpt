package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.document.Cl100kTokenCounter;
import com.haozgpt.module.knowledge.document.DocumentChunk;
import com.haozgpt.module.knowledge.document.DocumentParserRouter;
import com.haozgpt.module.knowledge.document.DocumentTextExtractor;
import com.haozgpt.module.knowledge.document.LocalDocumentParserAdapter;
import com.haozgpt.module.knowledge.document.ParsedBlock;
import com.haozgpt.module.knowledge.document.ParsedDocument;
import com.haozgpt.module.knowledge.document.StructuredDocumentChunker;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository.KnowledgeJob;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.DocumentRecord;
import com.haozgpt.module.system.api.ExternalServiceConfigurationApi;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class KnowledgeDocumentProcessorTest {

    private final KnowledgeRepository repository = mock(KnowledgeRepository.class);
    private final ObjectStorage objectStorage = mock(ObjectStorage.class);
    private final KnowledgeIndexService indexService = mock(KnowledgeIndexService.class);
    private final DocumentParserRouter parserRouter = new DocumentParserRouter(
            java.util.List.of(new LocalDocumentParserAdapter(
                    new DocumentTextExtractor())),
            mock(ExternalServiceConfigurationApi.class));
    private final KnowledgeDocumentProcessor processor = new KnowledgeDocumentProcessor(
            repository,
            objectStorage,
            parserRouter,
            new StructuredDocumentChunker(new Cl100kTokenCounter()),
            indexService,
            JsonMapper.builder().build());

    /**
     * 验证处理任务只依赖数据库 Bucket 和对象 Key 恢复原始文档。
     */
    @Test
    void readsStoredObjectAndPersistsChunks() {
        KnowledgeJob job = new KnowledgeJob(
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
        DocumentRecord document = new DocumentRecord(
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
                null);
        when(repository.findDocument(41L)).thenReturn(document);
        when(objectStorage.open("knowledge", "knowledge/7/41/object"))
                .thenReturn(new ByteArrayInputStream(
                        "# 标题\n\n正文内容".getBytes(StandardCharsets.UTF_8)));

        processor.process(job, () -> true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.List<DocumentChunk>> chunks =
                ArgumentCaptor.forClass(java.util.List.class);
        verify(repository).replaceChunks(
                eq(job),
                eq(41L),
                eq(3L),
                chunks.capture());
        assertThat(chunks.getValue()).hasSize(1);
        verify(repository).updateDocumentStatus(job, 41L, "INDEXING");
        verify(indexService).build(
                eq(7L),
                eq(41L),
                eq(3L),
                eq(job),
                any());
        verify(indexService).activate(7L, 3L, job);
    }

    /**
     * 验证 PDF 页码标记会作为分片来源路径保存。
     */
    @Test
    void keepsPdfPageAsChunkHeadingPath() {
        KnowledgeJob job = new KnowledgeJob(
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
        DocumentRecord document = new DocumentRecord(
                41L,
                7L,
                "manual.pdf",
                "MINIO",
                "knowledge",
                "knowledge/7/41/object",
                "application/pdf",
                32L,
                "hash",
                "PENDING",
                null,
                null,
                null);
        DocumentTextExtractor textExtractor = mock(DocumentTextExtractor.class);
        DocumentParserRouter pdfParserRouter = new DocumentParserRouter(
                java.util.List.of(new LocalDocumentParserAdapter(textExtractor)),
                mock(ExternalServiceConfigurationApi.class));
        KnowledgeDocumentProcessor pdfProcessor = new KnowledgeDocumentProcessor(
                repository,
                objectStorage,
                pdfParserRouter,
                new StructuredDocumentChunker(new Cl100kTokenCounter()),
                indexService,
                JsonMapper.builder().build());
        when(repository.findDocument(41L)).thenReturn(document);
        when(objectStorage.open("knowledge", "knowledge/7/41/object"))
                .thenReturn(new ByteArrayInputStream(new byte[] {1}));
        when(textExtractor.extract(
                        eq("manual.pdf"),
                        eq("application/pdf"),
                        any()))
                .thenReturn(new ParsedDocument(java.util.List.of(new ParsedBlock(
                        "第一页正文",
                        "",
                        1,
                        com.haozgpt.module.knowledge.document.BlockType.PAGE))));

        pdfProcessor.process(job, () -> true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.List<DocumentChunk>> chunks =
                ArgumentCaptor.forClass(java.util.List.class);
        verify(repository).replaceChunks(
                eq(job),
                eq(41L),
                eq(3L),
                chunks.capture());
        assertThat(chunks.getValue()).singleElement()
                .satisfies(chunk -> {
                    assertThat(chunk.headingPath()).isEmpty();
                    assertThat(chunk.pageNumber()).isEqualTo(1);
                });
    }

    /**
     * 验证索引失败由当前租约持有者统一记录任务和版本失败。
     */
    @Test
    void recordsIndexingFailureThroughOwnedJob() {
        KnowledgeJob job = new KnowledgeJob(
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
                null));
        when(objectStorage.open(any(), any()))
                .thenReturn(new ByteArrayInputStream(
                        "# 标题\n\n正文内容".getBytes(StandardCharsets.UTF_8)));
        doThrow(new IllegalStateException("Embedding 服务不可用"))
                .when(indexService)
                .build(eq(7L), eq(41L), eq(3L), eq(job), any());

        processor.process(job, () -> true);

        verify(repository).failJob(job, "INDEXING", "文档处理失败");
    }

    /**
     * 验证解析异常会记录失败阶段和脱敏摘要。
     */
    @Test
    void recordsParsingFailure() {
        KnowledgeJob job = new KnowledgeJob(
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
        when(repository.findDocument(41L)).thenReturn(new DocumentRecord(
                41L,
                7L,
                "broken.pdf",
                "MINIO",
                "knowledge",
                "knowledge/7/41/object",
                "application/pdf",
                3L,
                "hash",
                "PENDING",
                null,
                null,
                null));
        when(objectStorage.open(any(), any()))
                .thenReturn(new ByteArrayInputStream(new byte[] {1, 2, 3}));

        processor.process(job, () -> true);

        verify(repository).failJob(job, "PARSING", "文档内容无法解析");
    }

    /**
     * 验证索引已激活但任务确认未落库时，租约重领只补齐任务状态。
     */
    @Test
    void completesAlreadyActivatedJobWithoutReprocessing() {
        KnowledgeJob job = new KnowledgeJob(
                9L,
                41L,
                "PROCESS_DOCUMENT",
                "RUNNING",
                "INDEXING",
                3L,
                2,
                Instant.now(),
                Instant.now().plusSeconds(300),
                "worker-b",
                null,
                null);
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
                "AVAILABLE",
                null,
                null,
                3L));

        processor.process(job, () -> true);

        verify(repository).completeJob(job);
        verify(objectStorage, never()).open(any(), any());
        verify(indexService, never())
                .build(eq(7L), eq(41L), eq(3L), eq(job), any());
    }

    /**
     * 验证模型重建任务只重建活动索引，不重新读取和解析原文。
     */
    @Test
    void rebuildsEmbeddingIndexWithoutReprocessingDocuments() {
        KnowledgeJob job = new KnowledgeJob(
                10L,
                41L,
                "REBUILD_INDEX",
                "RUNNING",
                "INDEXING",
                4L,
                1,
                Instant.now(),
                Instant.now().plusSeconds(300),
                "worker-a",
                null,
                12L);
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
                "AVAILABLE",
                null,
                null,
                3L));
        when(repository.findKnowledgeBase(7L)).thenReturn(java.util.Optional.of(
                new KnowledgeRepository.KnowledgeBaseRecord(
                        7L,
                        "产品知识",
                        null,
                        11L,
                        "ACTIVE",
                        3L,
                        12L,
                        "PENDING",
                        null)));

        processor.process(job, () -> true);

        verify(repository).markEmbeddingRebuildRunning(job, 7L, 12L);
        verify(indexService).rebuild(
                eq(7L),
                eq(4L),
                eq(12L),
                eq(job),
                any());
        verify(indexService).activateRebuild(7L, 4L, 12L, job);
        verify(objectStorage, never()).open(any(), any());
        verify(repository, never())
                .updateDocumentStatus(
                        any(KnowledgeJob.class),
                        anyLong(),
                        any());
    }

    /**
     * 验证模型已经切换但任务终态未落库时，租约重领只补齐任务状态。
     */
    @Test
    void completesAlreadyActivatedEmbeddingRebuild() {
        KnowledgeJob job = new KnowledgeJob(
                10L,
                41L,
                "REBUILD_INDEX",
                "RUNNING",
                "INDEXING",
                4L,
                2,
                Instant.now(),
                Instant.now().plusSeconds(300),
                "worker-b",
                null,
                12L);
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
                "AVAILABLE",
                null,
                null,
                3L));
        when(repository.findKnowledgeBase(7L)).thenReturn(java.util.Optional.of(
                new KnowledgeRepository.KnowledgeBaseRecord(
                        7L,
                        "产品知识",
                        null,
                        12L,
                        "ACTIVE",
                        4L,
                        null,
                        "IDLE",
                        null)));

        processor.process(job, () -> true);

        verify(repository).completeJob(job);
        verify(indexService, never())
                .rebuild(
                        anyLong(),
                        anyLong(),
                        anyLong(),
                        any(KnowledgeJob.class),
                        any());
        verify(indexService, never())
                .activateRebuild(
                        anyLong(),
                        anyLong(),
                        anyLong(),
                        any(KnowledgeJob.class));
    }

    /**
     * 验证删除任务严格依次清理向量、原始对象和数据库记录。
     */
    @Test
    void deletesDocumentResourcesInRecoverableOrder() {
        KnowledgeJob job = new KnowledgeJob(
                11L,
                41L,
                "DELETE_DOCUMENT",
                "RUNNING",
                "CLEANING_VECTOR",
                3L,
                1,
                Instant.now(),
                Instant.now().plusSeconds(300),
                "worker-a",
                null,
                null);
        DocumentRecord document = new DocumentRecord(
                41L,
                7L,
                "guide.md",
                "MINIO",
                "knowledge",
                "knowledge/7/41/object",
                "text/markdown",
                32L,
                "hash",
                "DELETING",
                null,
                null,
                3L);
        when(repository.findDocument(41L)).thenReturn(document);
        when(repository.findDocumentVectorRecordIds(41L)).thenReturn(java.util.List.of(91L, 92L));

        processor.process(job, () -> true);

        var ordered = inOrder(repository, indexService, objectStorage);
        ordered.verify(repository).updateDeletionStage(job, "CLEANING_VECTOR");
        ordered.verify(repository).findDocumentVectorRecordIds(41L);
        ordered.verify(indexService)
                .deleteDocumentVectors(7L, java.util.List.of(91L, 92L), job);
        ordered.verify(repository).updateDeletionStage(job, "CLEANING_OBJECT");
        ordered.verify(objectStorage).delete("knowledge", "knowledge/7/41/object");
        ordered.verify(repository).updateDeletionStage(job, "CLEANING_DATABASE");
        ordered.verify(repository).completeDocumentDeletion(job, 41L);
        verify(objectStorage, never()).open(any(), any());
    }

    /**
     * 验证外部对象清理失败会保留可重试的删除失败状态。
     */
    @Test
    void recordsRecoverableDocumentDeletionFailure() {
        KnowledgeJob job = new KnowledgeJob(
                11L,
                41L,
                "DELETE_DOCUMENT",
                "RUNNING",
                "CLEANING_VECTOR",
                3L,
                1,
                Instant.now(),
                Instant.now().plusSeconds(300),
                "worker-a",
                null,
                null);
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
                "DELETING",
                null,
                null,
                3L));
        when(repository.findDocumentVectorRecordIds(41L)).thenReturn(java.util.List.of(91L));
        doThrow(new com.haozgpt.storage.core.exception.ObjectStorageException(
                        com.haozgpt.storage.core.exception.ObjectStorageErrorCode.UNAVAILABLE,
                        "对象存储不可用"))
                .when(objectStorage)
                .delete("knowledge", "knowledge/7/41/object");

        processor.process(job, () -> true);

        verify(repository).failJob(
                job,
                "CLEANING_OBJECT",
                "文档删除失败");
        verify(repository, never()).completeDocumentDeletion(job, 41L);
    }
}
