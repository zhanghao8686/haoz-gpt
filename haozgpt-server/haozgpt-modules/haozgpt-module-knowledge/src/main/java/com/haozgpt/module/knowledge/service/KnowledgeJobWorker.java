package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeJobWorker {

    private static final Duration LEASE_DURATION = Duration.ofMinutes(5);
    private static final long HEARTBEAT_SECONDS = 30L;

    private final KnowledgeJobRepository jobRepository;
    private final KnowledgeDocumentProcessor processor;
    private final ScheduledExecutorService heartbeatExecutor;
    private final String workerId = ManagementFactory.getRuntimeMXBean().getName();

    /**
     * 创建进程内知识任务工作线程。
     *
     * @param jobRepository 任务仓储
     * @param processor 文档处理器
     * @param heartbeatExecutor 租约心跳执行器
     */
    public KnowledgeJobWorker(
            KnowledgeJobRepository jobRepository,
            KnowledgeDocumentProcessor processor,
            @Qualifier("knowledgeJobHeartbeatExecutor")
            ScheduledExecutorService heartbeatExecutor) {
        this.jobRepository = jobRepository;
        this.processor = processor;
        this.heartbeatExecutor = heartbeatExecutor;
    }

    /**
     * 定时领取一条任务并完成处理。
     */
    @Scheduled(
            fixedDelayString = "${haozgpt.knowledge.worker.poll-interval:1000}",
            initialDelayString = "${haozgpt.knowledge.worker.initial-delay:5000}")
    public void processNext() {
        jobRepository.claimNext(workerId, Instant.now(), LEASE_DURATION)
                .ifPresent(this::processClaimedJob);
    }

    /**
     * 在任务处理期间定时续租，失去所有权后阻止旧工作线程继续落库。
     *
     * @param job 已领取任务
     */
    private void processClaimedJob(KnowledgeJobRepository.KnowledgeJob job) {
        AtomicBoolean leaseOwned = new AtomicBoolean(true);
        ScheduledFuture<?> heartbeat = heartbeatExecutor.scheduleAtFixedRate(
                () -> {
                    if (leaseOwned.get()
                            && !jobRepository.renewLease(
                                    job,
                                    Instant.now(),
                                    LEASE_DURATION)) {
                        leaseOwned.set(false);
                    }
                },
                HEARTBEAT_SECONDS,
                HEARTBEAT_SECONDS,
                TimeUnit.SECONDS);
        try {
            processor.process(job, leaseOwned::get);
        } finally {
            leaseOwned.set(false);
            heartbeat.cancel(false);
        }
    }
}
