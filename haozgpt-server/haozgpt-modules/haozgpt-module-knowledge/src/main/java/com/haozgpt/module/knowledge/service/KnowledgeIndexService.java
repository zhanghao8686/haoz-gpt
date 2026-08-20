package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository.IndexInput;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ConfirmedBuild;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository.KnowledgeJob;
import com.haozgpt.vector.core.model.VectorRecord;
import com.haozgpt.vector.core.port.VectorStore;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeIndexService {

    private static final String NAMESPACE = "KNOWLEDGE";

    private final KnowledgeIndexRepository repository;
    private final KnowledgeJobRepository jobRepository;
    private final KnowledgeImportJobRepository importJobRepository;
    private final KnowledgeModelInvoker modelInvoker;
    private final VectorStore vectorStore;

    /**
     * 创建知识索引服务。
     *
     * @param repository 索引仓储
     * @param jobRepository 任务仓储
     * @param importJobRepository 导入任务仓储
     * @param modelInvoker 模型调用器
     * @param vectorStore 向量存储端口
     */
    public KnowledgeIndexService(
            KnowledgeIndexRepository repository,
            KnowledgeJobRepository jobRepository,
            KnowledgeImportJobRepository importJobRepository,
            KnowledgeModelInvoker modelInvoker,
            VectorStore vectorStore) {
        this.repository = repository;
        this.jobRepository = jobRepository;
        this.importJobRepository = importJobRepository;
        this.modelInvoker = modelInvoker;
        this.vectorStore = vectorStore;
    }

    /**
     * 为新版本生成向量记录，失败时清理该版本且不切换旧活动版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @param documentId 当前处理文档主键
     * @param indexVersion 新索引版本
     * @param job 当前任务租约
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    public void build(
            long knowledgeBaseId,
            long documentId,
            long indexVersion,
            KnowledgeJob job,
            BooleanSupplier leaseOwned) {
        try {
            requireLease(leaseOwned);
            jobRepository.executeWithLease(
                    job,
                    () -> vectorStore.deleteVersion(
                            NAMESPACE,
                            knowledgeBaseId,
                            indexVersion));
            List<IndexInput> inputs =
                    repository.prepareVersion(
                            job,
                            knowledgeBaseId,
                            documentId,
                            indexVersion,
                            vectorStore.dimension());
            if (inputs.isEmpty()) {
                throw new IllegalStateException("知识索引没有可用分片");
            }
            long modelConfigId = inputs.getFirst().modelConfigId();
            if (inputs.stream().anyMatch(input -> input.modelConfigId() != modelConfigId)) {
                throw new IllegalStateException("知识索引包含不同 Embedding 模型");
            }
            upsertVectors(
                    knowledgeBaseId,
                    indexVersion,
                    modelConfigId,
                    inputs,
                    job,
                    leaseOwned);
        } catch (CancellationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw exception;
        }
    }

    /**
     * 使用目标模型重建当前活动内容的新向量版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 新索引版本
     * @param targetModelConfigId 目标嵌入模型配置主键
     * @param job 当前任务租约
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    public void rebuild(
            long knowledgeBaseId,
            long indexVersion,
            long targetModelConfigId,
            KnowledgeJob job,
            BooleanSupplier leaseOwned) {
        try {
            requireLease(leaseOwned);
            jobRepository.executeWithLease(
                    job,
                    () -> vectorStore.deleteVersion(
                            NAMESPACE,
                            knowledgeBaseId,
                            indexVersion));
            List<IndexInput> inputs = repository.prepareRebuildVersion(
                    job,
                    knowledgeBaseId,
                    indexVersion,
                    targetModelConfigId,
                    vectorStore.dimension());
            if (inputs.isEmpty()) {
                throw new IllegalStateException("知识索引没有可用活动分片");
            }
            upsertVectors(
                    knowledgeBaseId,
                    indexVersion,
                    targetModelConfigId,
                    inputs,
                    job,
                    leaseOwned);
        } catch (CancellationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw exception;
        }
    }

    /**
     * 为整批确认导入生成一个完整向量版本。
     *
     * @param build 整批构建上下文
     * @param job 当前导入任务租约
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    public void buildImportBatch(
            ConfirmedBuild build,
            ImportJob job,
            BooleanSupplier leaseOwned) {
        requireLease(leaseOwned);
        importJobRepository.executeWithLease(
                job,
                () -> vectorStore.deleteVersion(
                        NAMESPACE,
                        build.knowledgeBaseId(),
                        build.targetIndexVersion()));
        List<IndexInput> inputs = repository.prepareImportVersion(
                job,
                build.batchId(),
                build.knowledgeBaseId(),
                build.targetIndexVersion(),
                vectorStore.dimension());
        if (inputs.isEmpty()) {
            throw new IllegalStateException("知识索引没有可用分片");
        }
        long modelConfigId = inputs.getFirst().modelConfigId();
        if (inputs.stream().anyMatch(input -> input.modelConfigId() != modelConfigId)) {
            throw new IllegalStateException("知识索引包含不同 Embedding 模型");
        }
        requireLease(leaseOwned);
        List<List<Double>> vectors = modelInvoker.embed(
                modelConfigId,
                inputs.stream().map(IndexInput::text).toList());
        requireLease(leaseOwned);
        List<VectorRecord> records = java.util.stream.IntStream.range(0, inputs.size())
                .mapToObj(index -> new VectorRecord(
                        NAMESPACE,
                        build.knowledgeBaseId(),
                        inputs.get(index).recordId(),
                        build.targetIndexVersion(),
                        modelConfigId,
                        vectors.get(index)))
                .toList();
        repository.executeImportVectorWrite(
                job,
                records.stream().map(VectorRecord::recordId).toList(),
                () -> vectorStore.upsert(records));
        requireLease(leaseOwned);
    }

    /**
     * 原子激活已经完整写入的索引版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 新索引版本
     * @param job 当前任务租约
     */
    public void activate(
            long knowledgeBaseId,
            long indexVersion,
            KnowledgeJob job) {
        try {
            repository.activateVersion(knowledgeBaseId, indexVersion, job);
        } catch (CancellationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw exception;
        }
    }

    /**
     * 原子激活整批确认导入的新索引版本。
     *
     * @param build 整批构建上下文
     * @param job 当前导入任务租约
     */
    public void activateImportBatch(
            ConfirmedBuild build,
            ImportJob job) {
        repository.activateImportVersion(
                build.knowledgeBaseId(),
                build.targetIndexVersion(),
                job);
    }

    /**
     * 激活模型重建版本并切换知识库模型绑定。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 新索引版本
     * @param targetModelConfigId 目标嵌入模型配置主键
     * @param job 当前任务租约
     */
    public void activateRebuild(
            long knowledgeBaseId,
            long indexVersion,
            long targetModelConfigId,
            KnowledgeJob job) {
        try {
            repository.activateRebuildVersion(
                    knowledgeBaseId,
                    indexVersion,
                    targetModelConfigId,
                    job);
        } catch (CancellationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw exception;
        }
    }

    /**
     * 删除一份文档在当前知识库中的全部历史向量记录。
     *
     * @param knowledgeBaseId 知识库主键
     * @param recordIds 文档检索索引主键
     * @param job 当前删除任务租约
     */
    public void deleteDocumentVectors(
            long knowledgeBaseId,
            List<Long> recordIds,
            KnowledgeJob job) {
        jobRepository.executeWithLease(
                job,
                () -> vectorStore.deleteRecords(
                        NAMESPACE,
                        knowledgeBaseId,
                        recordIds));
    }

    /**
     * 调用指定模型并批量写入一个向量版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 索引版本
     * @param modelConfigId 嵌入模型配置主键
     * @param inputs 待向量化索引
     * @param job 当前任务租约
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    private void upsertVectors(
            long knowledgeBaseId,
            long indexVersion,
            long modelConfigId,
            List<IndexInput> inputs,
            KnowledgeJob job,
            BooleanSupplier leaseOwned) {
        requireLease(leaseOwned);
        List<List<Double>> vectors = modelInvoker.embed(
                modelConfigId,
                inputs.stream().map(IndexInput::text).toList());
        requireLease(leaseOwned);
        List<VectorRecord> records = java.util.stream.IntStream.range(0, inputs.size())
                .mapToObj(index -> new VectorRecord(
                        NAMESPACE,
                        knowledgeBaseId,
                        inputs.get(index).recordId(),
                        indexVersion,
                        modelConfigId,
                        vectors.get(index)))
                .toList();
        repository.executeVectorWrite(
                job,
                records.stream().map(VectorRecord::recordId).toList(),
                () -> vectorStore.upsert(records));
        requireLease(leaseOwned);
    }

    /**
     * 在耗时步骤之间确认当前工作线程仍持有任务租约。
     *
     * @param leaseOwned 租约状态
     */
    private void requireLease(BooleanSupplier leaseOwned) {
        if (!leaseOwned.getAsBoolean()) {
            throw new CancellationException("知识任务租约已失效");
        }
    }

}
