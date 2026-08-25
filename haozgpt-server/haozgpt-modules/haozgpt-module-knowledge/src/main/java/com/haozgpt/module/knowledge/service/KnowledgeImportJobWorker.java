package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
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

/**
 * 进程内知识导入任务工作线程。
 */
@Component
public class KnowledgeImportJobWorker {

    private static final Duration LEASE_DURATION = Duration.ofMinutes(5);
    private static final long HEARTBEAT_SECONDS = 30L;

    private final KnowledgeImportJobRepository jobRepository;
    private final KnowledgePreviewProcessor previewProcessor;
    private final KnowledgeImportBatchProcessor batchProcessor;
    private final ScheduledExecutorService heartbeatExecutor;
    private final String workerId =
            ManagementFactory.getRuntimeMXBean().getName() + "-knowledge-import";

    /**
     * 创建知识导入任务工作线程。
     *
     * @param jobRepository 导入任务仓储
     * @param previewProcessor 预览处理器
     * @param batchProcessor 确认批次处理器
     * @param heartbeatExecutor 租约心跳执行器
     */
    public KnowledgeImportJobWorker(
            KnowledgeImportJobRepository jobRepository,
            KnowledgePreviewProcessor previewProcessor,
            KnowledgeImportBatchProcessor batchProcessor,
            @Qualifier("knowledgeJobHeartbeatExecutor")
            ScheduledExecutorService heartbeatExecutor) {
        this.jobRepository = jobRepository;
        this.previewProcessor = previewProcessor;
        this.batchProcessor = batchProcessor;
        this.heartbeatExecutor = heartbeatExecutor;
    }

    /**
     * 定时领取一条导入任务。
     */
    @Scheduled(
            fixedDelayString = "${haozgpt.knowledge.import-worker.poll-interval:1000}",
            initialDelayString = "${haozgpt.knowledge.import-worker.initial-delay:5000}")
    public void processNext() {
        jobRepository.claimNext(workerId, Instant.now(), LEASE_DURATION)
                .ifPresent(this::processClaimedJob);
    }

    /**
     * 在处理期间维护任务租约。
     *
     * @param job 已领取任务
     */
    private void processClaimedJob(
            KnowledgeImportJobRepository.ImportJob job) {
        if (jobRepository.cancelIfRequested(job)) {
            return;
        }
        AtomicBoolean leaseOwned = new AtomicBoolean(true);
        ScheduledFuture<?> heartbeat = heartbeatExecutor.scheduleAtFixedRate(
                () -> {
                    if (!leaseOwned.get()) {
                        return;
                    }
                    if (jobRepository.cancelIfRequested(job)
                            || !jobRepository.renewLease(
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
            if ("PREVIEW".equals(job.jobType())) {
                previewProcessor.process(
                        job,
                        () -> taskRemainsActive(job, leaseOwned));
            } else {
                batchProcessor.process(
                        job,
                        () -> taskRemainsActive(job, leaseOwned));
            }
        } finally {
            leaseOwned.set(false);
            heartbeat.cancel(false);
        }
    }

    /**
     * 在导入阶段边界同时检查租约和管理员取消请求。
     *
     * @param job 当前任务
     * @param leaseOwned 当前租约状态
     * @return 是否可以继续处理
     */
    private boolean taskRemainsActive(
            KnowledgeImportJobRepository.ImportJob job,
            AtomicBoolean leaseOwned) {
        if (!leaseOwned.get()) {
            return false;
        }
        if (jobRepository.cancelIfRequested(job)) {
            leaseOwned.set(false);
            return false;
        }
        return true;
    }
}
