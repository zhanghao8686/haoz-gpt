package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository.IndexInput;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ConfirmedBuild;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository.KnowledgeJob;
import com.haozgpt.vector.core.model.VectorRecord;
import com.haozgpt.vector.core.port.VectorStore;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class KnowledgeIndexServiceTest {

    private final KnowledgeIndexRepository repository = mock(KnowledgeIndexRepository.class);
    private final KnowledgeJobRepository jobRepository = mock(KnowledgeJobRepository.class);
    private final KnowledgeImportJobRepository importJobRepository =
            mock(KnowledgeImportJobRepository.class);
    private final KnowledgeModelInvoker modelInvoker = mock(KnowledgeModelInvoker.class);
    private final VectorStore vectorStore = mock(VectorStore.class);
    private final KnowledgeJob job = new KnowledgeJob(
            9L,
            41L,
            "PROCESS_DOCUMENT",
            "RUNNING",
            "INDEXING",
            3L,
            1,
            Instant.now(),
            Instant.now().plusSeconds(300),
            "worker-a",
            null,
            null);
    private final ImportJob importJob = new ImportJob(
            19L,
            51L,
            null,
            2L,
            "CONFIRM_BUILD",
            "RUNNING",
            "INDEXING",
            1,
            Instant.now(),
            Instant.now().plusSeconds(300),
            "worker-import",
            null);
    private final ConfirmedBuild importBuild =
            new ConfirmedBuild(51L, 7L, 6L, false);
    private final KnowledgeIndexService service =
            new KnowledgeIndexService(
                    repository,
                    jobRepository,
                    importJobRepository,
                    modelInvoker,
                    vectorStore);

    /**
     * 默认让测试任务持有租约并执行受保护的外部写操作。
     */
    @BeforeEach
    void executeOwnedLeaseActions() {
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(jobRepository).executeWithLease(eq(job), any(Runnable.class));
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(2).run();
            return null;
        }).when(repository).executeVectorWrite(
                eq(job),
                anyList(),
                any(Runnable.class));
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(importJobRepository).executeWithLease(
                eq(importJob),
                any(Runnable.class));
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(2).run();
            return null;
        }).when(repository).executeImportVectorWrite(
                eq(importJob),
                anyList(),
                any(Runnable.class));
    }

    /**
     * 验证向量构建失败时清理新版本并保留旧活动版本。
     */
    @Test
    void keepsOldActiveVersionWhenEmbeddingFails() {
        when(vectorStore.dimension()).thenReturn(1024);
        when(repository.prepareVersion(job, 7L, 41L, 3L, 1024))
                .thenReturn(List.of(new IndexInput(91L, "正文", 8L)));
        when(modelInvoker.embed(8L, List.of("正文")))
                .thenThrow(new IllegalStateException("Embedding 服务不可用"));

        assertThatThrownBy(() -> service.build(7L, 41L, 3L, job, () -> true))
                .hasMessageContaining("Embedding");

        verify(vectorStore).deleteVersion("KNOWLEDGE", 7L, 3L);
        verify(repository, never()).activateVersion(7L, 3L, job);
    }

    /**
     * 验证模型重建使用目标模型生成新版本向量。
     */
    @Test
    void rebuildsActiveIndexesWithTargetEmbeddingModel() {
        when(vectorStore.dimension()).thenReturn(1024);
        when(repository.prepareRebuildVersion(job, 7L, 3L, 12L, 1024))
                .thenReturn(List.of(new IndexInput(91L, "正文", 12L)));
        when(modelInvoker.embed(12L, List.of("正文")))
                .thenReturn(List.of(java.util.Collections.nCopies(1024, 0.1)));

        service.rebuild(7L, 3L, 12L, job, () -> true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<VectorRecord>> records = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).upsert(records.capture());
        assertThat(records.getValue()).singleElement().satisfies(record -> {
            assertThat(record.scopeId()).isEqualTo(7L);
            assertThat(record.indexVersion()).isEqualTo(3L);
            assertThat(record.embeddingModelConfigId()).isEqualTo(12L);
        });
    }

    /**
     * 验证租约重领后会先清理同版本遗留向量再重新写入。
     */
    @Test
    void clearsAbandonedVectorsBeforeRetryingVersion() {
        when(vectorStore.dimension()).thenReturn(1024);
        when(repository.prepareVersion(job, 7L, 41L, 3L, 1024))
                .thenReturn(List.of(new IndexInput(91L, "正文", 8L)));
        when(modelInvoker.embed(8L, List.of("正文")))
                .thenReturn(List.of(java.util.Collections.nCopies(1024, 0.1)));

        service.build(7L, 41L, 3L, job, () -> true);

        var ordered = inOrder(vectorStore, repository);
        ordered.verify(vectorStore).deleteVersion("KNOWLEDGE", 7L, 3L);
        ordered.verify(repository).prepareVersion(job, 7L, 41L, 3L, 1024);
        ordered.verify(vectorStore).upsert(any());
        verify(jobRepository)
                .executeWithLease(eq(job), any(Runnable.class));
        verify(repository).executeVectorWrite(
                eq(job),
                eq(List.of(91L)),
                any(Runnable.class));
    }

    /**
     * 验证整批导入先清理目标版本，并为全部检索索引写入向量。
     */
    @Test
    void buildsVectorsForEveryImportIndexAfterClearingTargetVersion() {
        when(vectorStore.dimension()).thenReturn(1024);
        when(repository.prepareImportVersion(importJob, 51L, 7L, 6L, 1024))
                .thenReturn(List.of(
                        new IndexInput(101L, "来源正文", 8L),
                        new IndexInput(102L, "登录失败怎么办？", 8L),
                        new IndexInput(103L, "请先检查账号状态。", 8L)));
        when(modelInvoker.embed(
                        8L,
                        List.of("来源正文", "登录失败怎么办？", "请先检查账号状态。")))
                .thenReturn(List.of(
                        java.util.Collections.nCopies(1024, 0.1),
                        java.util.Collections.nCopies(1024, 0.2),
                        java.util.Collections.nCopies(1024, 0.3)));

        service.buildImportBatch(importBuild, importJob, () -> true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<VectorRecord>> records = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).upsert(records.capture());
        assertThat(records.getValue())
                .extracting(VectorRecord::recordId)
                .containsExactly(101L, 102L, 103L);
        assertThat(records.getValue())
                .extracting(VectorRecord::indexVersion)
                .containsOnly(6L);
        var ordered = inOrder(vectorStore, repository, modelInvoker);
        ordered.verify(vectorStore).deleteVersion("KNOWLEDGE", 7L, 6L);
        ordered.verify(repository)
                .prepareImportVersion(importJob, 51L, 7L, 6L, 1024);
        ordered.verify(modelInvoker).embed(
                8L,
                List.of("来源正文", "登录失败怎么办？", "请先检查账号状态。"));
        ordered.verify(repository).executeImportVectorWrite(
                eq(importJob),
                eq(List.of(101L, 102L, 103L)),
                any(Runnable.class));
    }

    /**
     * 验证整批向量失败后重试会再次清理目标版本，只写入成功重试结果。
     */
    @Test
    void clearsTargetImportVectorsAgainBeforeSuccessfulRetry() {
        when(vectorStore.dimension()).thenReturn(1024);
        when(repository.prepareImportVersion(importJob, 51L, 7L, 6L, 1024))
                .thenReturn(List.of(new IndexInput(101L, "来源正文", 8L)));
        when(modelInvoker.embed(8L, List.of("来源正文")))
                .thenThrow(new IllegalStateException("Embedding 服务不可用"))
                .thenReturn(List.of(java.util.Collections.nCopies(1024, 0.1)));

        assertThatThrownBy(() ->
                        service.buildImportBatch(importBuild, importJob, () -> true))
                .hasMessageContaining("Embedding");

        service.buildImportBatch(importBuild, importJob, () -> true);

        verify(vectorStore, times(2))
                .deleteVersion("KNOWLEDGE", 7L, 6L);
        verify(vectorStore, times(1)).upsert(any());
        verify(repository, times(1)).executeImportVectorWrite(
                eq(importJob),
                eq(List.of(101L)),
                any(Runnable.class));
    }
}
