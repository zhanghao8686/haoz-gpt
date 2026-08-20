package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ConfirmedBuild;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Service;

/**
 * 将已确认导入批次物化为正式知识数据并构建整批索引。
 */
@Service
public class KnowledgeImportBatchProcessor {

    private final KnowledgeImportRepository importRepository;
    private final KnowledgeImportJobRepository jobRepository;
    private final KnowledgeIndexService indexService;

    /**
     * 创建确认导入批次处理器。
     *
     * @param importRepository 导入批次仓储
     * @param jobRepository 导入任务仓储
     * @param indexService 知识索引服务
     */
    public KnowledgeImportBatchProcessor(
            KnowledgeImportRepository importRepository,
            KnowledgeImportJobRepository jobRepository,
            KnowledgeIndexService indexService) {
        this.importRepository = importRepository;
        this.jobRepository = jobRepository;
        this.indexService = indexService;
    }

    /**
     * 处理一条确认构建任务。
     *
     * @param job 已领取任务
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    public void process(ImportJob job, BooleanSupplier leaseOwned) {
        if (!"CONFIRM_BUILD".equals(job.jobType()) || job.fileId() != null) {
            jobRepository.fail(job, "VALIDATING", "导入任务类型不受支持");
            return;
        }
        String stage = "WRITING";
        try {
            requireLease(leaseOwned);
            ConfirmedBuild build = importRepository.materializeConfirmedBatch(job);
            if (build.alreadyActivated()) {
                jobRepository.complete(job);
                return;
            }
            stage = "INDEXING";
            jobRepository.updateStage(job, stage);
            indexService.buildImportBatch(build, job, leaseOwned);
            requireLease(leaseOwned);
            indexService.activateImportBatch(build, job);
            jobRepository.complete(job);
        } catch (CancellationException exception) {
            return;
        } catch (RuntimeException exception) {
            fail(job, stage, "确认导入构建失败", leaseOwned);
        }
    }

    /**
     * 同时记录正式批次和任务失败。
     *
     * @param job 当前任务
     * @param stage 失败阶段
     * @param summary 脱敏错误摘要
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    private void fail(
            ImportJob job,
            String stage,
            String summary,
            BooleanSupplier leaseOwned) {
        if (!leaseOwned.getAsBoolean()) {
            return;
        }
        importRepository.failConfirmedBatch(job, stage, summary);
        jobRepository.fail(job, stage, summary);
    }

    /**
     * 校验当前工作线程仍持有任务租约。
     *
     * @param leaseOwned 租约状态
     */
    private void requireLease(BooleanSupplier leaseOwned) {
        if (!leaseOwned.getAsBoolean()) {
            throw new CancellationException("知识导入任务租约已失效");
        }
    }
}
