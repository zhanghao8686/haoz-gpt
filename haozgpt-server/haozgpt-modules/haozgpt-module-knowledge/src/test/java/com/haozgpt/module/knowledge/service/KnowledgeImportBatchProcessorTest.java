package com.haozgpt.module.knowledge.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ConfirmedBuild;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class KnowledgeImportBatchProcessorTest {

    private final KnowledgeImportRepository importRepository =
            mock(KnowledgeImportRepository.class);
    private final KnowledgeImportJobRepository jobRepository =
            mock(KnowledgeImportJobRepository.class);
    private final KnowledgeIndexService indexService =
            mock(KnowledgeIndexService.class);
    private final KnowledgeImportBatchProcessor processor =
            new KnowledgeImportBatchProcessor(
                    importRepository,
                    jobRepository,
                    indexService);

    /**
     * 验证整批向量构建失败时不激活目标版本，并记录可重试失败。
     */
    @Test
    void doesNotActivateImportVersionWhenVectorBuildFails() {
        ImportJob job = new ImportJob(
                19L,
                51L,
                null,
                2L,
                "CONFIRM_BUILD",
                "RUNNING",
                "WRITING",
                1,
                Instant.now(),
                Instant.now().plusSeconds(300),
                "worker-import",
                null);
        ConfirmedBuild build = new ConfirmedBuild(51L, 7L, 6L, false);
        BooleanSupplier leaseOwned = () -> true;
        when(importRepository.materializeConfirmedBatch(job)).thenReturn(build);
        doThrow(new IllegalStateException("Embedding 服务不可用"))
                .when(indexService)
                .buildImportBatch(eq(build), eq(job), any(BooleanSupplier.class));

        processor.process(job, leaseOwned);

        verify(indexService, never()).activateImportBatch(build, job);
        verify(importRepository)
                .failConfirmedBatch(job, "INDEXING", "确认导入构建失败");
        verify(jobRepository)
                .fail(job, "INDEXING", "确认导入构建失败");
    }
}
