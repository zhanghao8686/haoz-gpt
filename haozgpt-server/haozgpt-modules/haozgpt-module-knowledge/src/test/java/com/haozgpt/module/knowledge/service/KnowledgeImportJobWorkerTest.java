package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class KnowledgeImportJobWorkerTest {

    /**
     * 验证预览任务处理期间续租，并在处理结束后取消心跳。
     */
    @Test
    void renewsLeaseWhileProcessingPreview() {
        KnowledgeImportJobRepository jobRepository =
                mock(KnowledgeImportJobRepository.class);
        KnowledgePreviewProcessor processor = mock(KnowledgePreviewProcessor.class);
        KnowledgeImportBatchProcessor batchProcessor =
                mock(KnowledgeImportBatchProcessor.class);
        ScheduledExecutorService heartbeatExecutor =
                mock(ScheduledExecutorService.class);
        ScheduledFuture<?> heartbeat = mock(ScheduledFuture.class);
        AtomicReference<Runnable> heartbeatTask = new AtomicReference<>();
        ImportJob job = previewJob();
        when(jobRepository.claimNext(any(), any(), eq(Duration.ofMinutes(5))))
                .thenReturn(Optional.of(job));
        when(jobRepository.renewLease(eq(job), any(), eq(Duration.ofMinutes(5))))
                .thenReturn(true);
        when(heartbeatExecutor.scheduleAtFixedRate(
                        any(Runnable.class),
                        eq(30L),
                        eq(30L),
                        eq(TimeUnit.SECONDS)))
                .thenAnswer(invocation -> {
                    heartbeatTask.set(invocation.getArgument(0));
                    return heartbeat;
                });
        doAnswer(invocation -> {
                    heartbeatTask.get().run();
                    return null;
                })
                .when(processor)
                .process(eq(job), any());
        KnowledgeImportJobWorker worker =
                new KnowledgeImportJobWorker(
                        jobRepository,
                        processor,
                        batchProcessor,
                        heartbeatExecutor);

        worker.processNext();

        ArgumentCaptor<Runnable> scheduledTask =
                ArgumentCaptor.forClass(Runnable.class);
        verify(heartbeatExecutor).scheduleAtFixedRate(
                scheduledTask.capture(),
                eq(30L),
                eq(30L),
                eq(TimeUnit.SECONDS));
        verify(jobRepository).renewLease(eq(job), any(), eq(Duration.ofMinutes(5)));
        verify(processor).process(eq(job), any());
        verify(heartbeat).cancel(false);
        assertThat(scheduledTask.getValue()).isSameAs(heartbeatTask.get());
    }

    /**
     * 验证没有可领取任务时不会创建心跳或调用处理器。
     */
    @Test
    void doesNothingWhenNoJobIsAvailable() {
        KnowledgeImportJobRepository jobRepository =
                mock(KnowledgeImportJobRepository.class);
        KnowledgePreviewProcessor processor = mock(KnowledgePreviewProcessor.class);
        KnowledgeImportBatchProcessor batchProcessor =
                mock(KnowledgeImportBatchProcessor.class);
        ScheduledExecutorService heartbeatExecutor =
                mock(ScheduledExecutorService.class);
        when(jobRepository.claimNext(any(), any(), eq(Duration.ofMinutes(5))))
                .thenReturn(Optional.empty());
        KnowledgeImportJobWorker worker =
                new KnowledgeImportJobWorker(
                        jobRepository,
                        processor,
                        batchProcessor,
                        heartbeatExecutor);

        worker.processNext();

        verify(heartbeatExecutor, never())
                .scheduleAtFixedRate(any(), any(Long.class), any(Long.class), any());
        verify(processor, never()).process(any(), any());
    }

    /**
     * 创建当前工作线程已领取的预览任务。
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
                "PARSING",
                1,
                Instant.now(),
                Instant.now().plusSeconds(300),
                "worker-a",
                null);
    }
}
