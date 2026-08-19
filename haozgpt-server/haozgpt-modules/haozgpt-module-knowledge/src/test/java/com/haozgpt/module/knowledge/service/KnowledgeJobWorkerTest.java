package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository.KnowledgeJob;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class KnowledgeJobWorkerTest {

    /**
     * 验证运行任务会建立 30 秒心跳并在处理结束后取消。
     */
    @Test
    void renewsLeaseWhileProcessing() {
        KnowledgeJobRepository jobRepository = mock(KnowledgeJobRepository.class);
        KnowledgeDocumentProcessor processor = mock(KnowledgeDocumentProcessor.class);
        ScheduledExecutorService heartbeatExecutor = mock(ScheduledExecutorService.class);
        ScheduledFuture<?> heartbeat = mock(ScheduledFuture.class);
        AtomicReference<Runnable> heartbeatTask = new AtomicReference<>();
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
        KnowledgeJobWorker worker =
                new KnowledgeJobWorker(jobRepository, processor, heartbeatExecutor);

        worker.processNext();

        ArgumentCaptor<Runnable> scheduledTask = ArgumentCaptor.forClass(Runnable.class);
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
}
