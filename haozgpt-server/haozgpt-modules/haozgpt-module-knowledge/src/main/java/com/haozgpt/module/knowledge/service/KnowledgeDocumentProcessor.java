package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.document.DocumentParserAdapter.DocumentSource;
import com.haozgpt.module.knowledge.document.DocumentParserRouter;
import com.haozgpt.module.knowledge.document.DocumentParserRouter.DocumentParseResult;
import com.haozgpt.module.knowledge.document.DocumentParserRouter.ParserSelection;
import com.haozgpt.module.knowledge.document.DocumentParsingException;
import com.haozgpt.module.knowledge.document.ParsedDocument;
import com.haozgpt.module.knowledge.document.StructuredDocumentChunker;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository.KnowledgeJob;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.DocumentRecord;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class KnowledgeDocumentProcessor {

    private final KnowledgeRepository repository;
    private final ObjectStorage objectStorage;
    private final DocumentParserRouter parserRouter;
    private final StructuredDocumentChunker chunker;
    private final KnowledgeIndexService indexService;
    private final ObjectMapper objectMapper;

    /**
     * 创建文档处理器。
     *
     * @param repository 知识库仓储
     * @param objectStorage 对象存储端口
     * @param parserRouter 文档解析路由器
     * @param chunker 结构化分片器
     * @param indexService 知识索引服务
     * @param objectMapper JSON 编解码器
     */
    public KnowledgeDocumentProcessor(
            KnowledgeRepository repository,
            ObjectStorage objectStorage,
            DocumentParserRouter parserRouter,
            StructuredDocumentChunker chunker,
            KnowledgeIndexService indexService,
            ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectStorage = objectStorage;
        this.parserRouter = parserRouter;
        this.chunker = chunker;
        this.indexService = indexService;
        this.objectMapper = objectMapper;
    }

    /**
     * 从对象存储恢复原文件并处理到分片完成。
     *
     * @param job 已领取任务
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    public void process(KnowledgeJob job, BooleanSupplier leaseOwned) {
        DocumentRecord document = repository.findDocument(job.documentId());
        if (!leaseOwned.getAsBoolean()) {
            return;
        }
        if ("DELETE_DOCUMENT".equals(job.jobType())) {
            deleteDocument(job, document, leaseOwned);
            return;
        }
        if ("REBUILD_INDEX".equals(job.jobType())) {
            rebuildEmbeddingIndex(job, document.knowledgeBaseId(), leaseOwned);
            return;
        }
        if ("AVAILABLE".equals(document.processingStatus())
                && document.activeIndexVersion() != null
                && document.activeIndexVersion() == job.indexVersion()) {
            repository.completeJob(job);
            return;
        }
        String stage = "PARSING";
        try {
            repository.updateDocumentStatus(job, document.id(), "PARSING");
            DocumentParseResult parseResult = parserRouter.parse(
                    new DocumentSource(
                            document.fileName(),
                            document.contentType(),
                            document.contentSize(),
                            () -> objectStorage.open(
                                    document.bucket(),
                                    document.objectKey())),
                    ParserSelection.fromSnapshot(
                            objectMapper,
                            document.parserType(),
                            document.parserServiceConfigId(),
                            document.parserFallbackPolicy(),
                            document.parserConfigSnapshot()));
            ParsedDocument parsedDocument = parseResult.document();
            if (parseResult.fallbackApplied()) {
                repository.markParserFallbackApplied(job, document.id());
            }
            stage = "CHUNKING";
            if (!leaseOwned.getAsBoolean()) {
                return;
            }
            repository.updateDocumentStatus(job, document.id(), "CHUNKING");
            var chunks = chunker.chunk(parsedDocument);
            if (chunks.isEmpty()) {
                throw new DocumentParsingException(
                        new IllegalArgumentException("document has no extractable text"));
            }
            if (!leaseOwned.getAsBoolean()) {
                return;
            }
            repository.replaceChunks(
                    job,
                    document.id(),
                    job.indexVersion(),
                    chunks);
            stage = "INDEXING";
            repository.updateDocumentStatus(job, document.id(), "INDEXING");
            indexService.build(
                    document.knowledgeBaseId(),
                    document.id(),
                    job.indexVersion(),
                    job,
                    leaseOwned);
            if (!leaseOwned.getAsBoolean()) {
                return;
            }
            indexService.activate(
                    document.knowledgeBaseId(),
                    job.indexVersion(),
                    job);
        } catch (CancellationException exception) {
            return;
        } catch (DocumentParsingException exception) {
            fail(job, "PARSING", exception.getMessage(), leaseOwned);
        } catch (ObjectStorageException exception) {
            fail(job, "PARSING", "原文件暂时无法读取", leaseOwned);
        } catch (RuntimeException exception) {
            fail(job, stage, "文档处理失败", leaseOwned);
        }
    }

    /**
     * 按可重试顺序清理文档向量、原始对象和数据库分片。
     *
     * @param job 已领取删除任务
     * @param document 待删除文档
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    private void deleteDocument(
            KnowledgeJob job,
            DocumentRecord document,
            BooleanSupplier leaseOwned) {
        if ("DELETED".equals(document.processingStatus())) {
            repository.completeJob(job);
            return;
        }
        String stage = "CLEANING_VECTOR";
        try {
            requireLease(leaseOwned);
            repository.updateDeletionStage(job, stage);
            List<Long> vectorRecordIds =
                    repository.findDocumentVectorRecordIds(document.id());
            indexService.deleteDocumentVectors(
                    document.knowledgeBaseId(),
                    vectorRecordIds,
                    job);

            stage = "CLEANING_OBJECT";
            requireLease(leaseOwned);
            repository.updateDeletionStage(job, stage);
            objectStorage.delete(document.bucket(), document.objectKey());

            stage = "CLEANING_DATABASE";
            requireLease(leaseOwned);
            repository.updateDeletionStage(job, stage);
            repository.completeDocumentDeletion(job, document.id());
        } catch (CancellationException exception) {
            return;
        } catch (RuntimeException exception) {
            fail(job, stage, "文档删除失败", leaseOwned);
        }
    }

    /**
     * 使用目标模型重建当前活动索引，失败时保留旧模型和旧活动版本。
     *
     * @param job 已领取重建任务
     * @param knowledgeBaseId 知识库主键
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    private void rebuildEmbeddingIndex(
            KnowledgeJob job,
            long knowledgeBaseId,
            BooleanSupplier leaseOwned) {
        Long targetModelConfigId = job.targetEmbeddingModelConfigId();
        if (targetModelConfigId == null) {
            repository.failJob(job, "INDEXING", "索引重建任务缺少目标模型");
            return;
        }
        var knowledgeBase = repository.findKnowledgeBase(knowledgeBaseId)
                .orElseThrow(() -> new IllegalStateException("知识库不存在"));
        if (knowledgeBase.embeddingModelConfigId() == targetModelConfigId
                && java.util.Objects.equals(
                        knowledgeBase.activeIndexVersion(),
                        job.indexVersion())
                && "IDLE".equals(knowledgeBase.embeddingRebuildStatus())) {
            repository.completeJob(job);
            return;
        }
        try {
            if (!leaseOwned.getAsBoolean()) {
                return;
            }
            repository.markEmbeddingRebuildRunning(
                    job,
                    knowledgeBaseId,
                    targetModelConfigId);
            indexService.rebuild(
                    knowledgeBaseId,
                    job.indexVersion(),
                    targetModelConfigId,
                    job,
                    leaseOwned);
            if (!leaseOwned.getAsBoolean()) {
                return;
            }
            indexService.activateRebuild(
                    knowledgeBaseId,
                    job.indexVersion(),
                    targetModelConfigId,
                    job);
        } catch (CancellationException exception) {
            return;
        } catch (RuntimeException exception) {
            if (leaseOwned.getAsBoolean()) {
                repository.failJob(
                        job,
                        "INDEXING",
                        "知识索引重建失败");
            }
            return;
        }
    }

    /**
     * 同时记录文档和任务失败。
     *
     * @param job 当前任务
     * @param stage 失败阶段
     * @param summary 脱敏摘要
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    private void fail(
            KnowledgeJob job,
            String stage,
            String summary,
            BooleanSupplier leaseOwned) {
        if (leaseOwned.getAsBoolean()) {
            repository.failJob(job, stage, summary);
        }
    }

    /**
     * 确认当前工作线程仍持有任务租约。
     *
     * @param leaseOwned 租约状态
     */
    private void requireLease(BooleanSupplier leaseOwned) {
        if (!leaseOwned.getAsBoolean()) {
            throw new CancellationException("知识任务租约已失效");
        }
    }

}
