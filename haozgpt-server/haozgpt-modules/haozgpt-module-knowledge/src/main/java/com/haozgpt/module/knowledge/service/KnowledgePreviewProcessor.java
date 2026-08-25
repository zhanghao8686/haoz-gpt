package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.document.Cl100kTokenCounter;
import com.haozgpt.module.knowledge.document.DocumentChunk;
import com.haozgpt.module.knowledge.document.DocumentChunkingService;
import com.haozgpt.module.knowledge.document.DocumentParserAdapter.DocumentSource;
import com.haozgpt.module.knowledge.document.DocumentParserRouter;
import com.haozgpt.module.knowledge.document.DocumentParserRouter.DocumentParseResult;
import com.haozgpt.module.knowledge.document.DocumentParserRouter.ParserSelection;
import com.haozgpt.module.knowledge.document.DocumentParsingException;
import com.haozgpt.module.knowledge.document.ParsedDocument;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportBatchRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportFileRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.PreviewItemDraft;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * 从暂存对象生成分片或问答对预览。
 */
@Service
public class KnowledgePreviewProcessor {

    private static final int MAX_SOURCE_EXCERPT_LENGTH = 2000;

    private final KnowledgeImportRepository importRepository;
    private final KnowledgeImportJobRepository jobRepository;
    private final ObjectStorage objectStorage;
    private final DocumentParserRouter parserRouter;
    private final DocumentChunkingService chunkingService;
    private final KnowledgeQaExtractor qaExtractor;
    private final Cl100kTokenCounter tokenCounter;
    private final ObjectMapper objectMapper;

    /**
     * 创建知识预览处理器。
     *
     * @param importRepository 导入仓储
     * @param jobRepository 导入任务仓储
     * @param objectStorage 对象存储端口
     * @param parserRouter 文档解析路由器
     * @param chunkingService 分片服务
     * @param qaExtractor 问答对提取器
     * @param tokenCounter Token 计数器
     * @param objectMapper JSON 编解码器
     */
    public KnowledgePreviewProcessor(
            KnowledgeImportRepository importRepository,
            KnowledgeImportJobRepository jobRepository,
            ObjectStorage objectStorage,
            DocumentParserRouter parserRouter,
            DocumentChunkingService chunkingService,
            KnowledgeQaExtractor qaExtractor,
            Cl100kTokenCounter tokenCounter,
            ObjectMapper objectMapper) {
        this.importRepository = importRepository;
        this.jobRepository = jobRepository;
        this.objectStorage = objectStorage;
        this.parserRouter = parserRouter;
        this.chunkingService = chunkingService;
        this.qaExtractor = qaExtractor;
        this.tokenCounter = tokenCounter;
        this.objectMapper = objectMapper;
    }

    /**
     * 处理当前租约对应的预览任务。
     *
     * @param job 已领取任务
     * @param leaseOwned 当前工作线程是否仍持有租约
     */
    public void process(ImportJob job, BooleanSupplier leaseOwned) {
        if (!"PREVIEW".equals(job.jobType()) || job.fileId() == null) {
            jobRepository.fail(job, "VALIDATING", "导入任务类型不受支持");
            return;
        }
        String stage = "VALIDATING";
        try {
            requireLease(leaseOwned);
            ImportBatchRecord batch = importRepository.findBatch(job.batchId());
            if (batch.previewGeneration() != job.generation()) {
                jobRepository.discardStale(job);
                return;
            }
            ImportFileRecord file = importRepository
                    .findFile(job.batchId(), job.fileId())
                    .orElseThrow(() -> new CancellationException("暂存文件已移除"));
            KnowledgeImportParameters parameters = KnowledgeImportParameters.fromJson(
                    objectMapper,
                    batch.processingMode(),
                    batch.chunkStrategy(),
                    batch.processingParameters(),
                    batch.qaModelConfigId());
            importRepository.markFileProcessing(job);

            stage = "PARSING";
            jobRepository.updateStage(job, stage);
            DocumentParseResult parseResult = parserRouter.parse(
                    new DocumentSource(
                            file.fileName(),
                            file.contentType(),
                            file.contentSize(),
                            () -> objectStorage.open(
                                    file.bucket(),
                                    file.objectKey())),
                    ParserSelection.fromSnapshot(
                            objectMapper,
                            batch.parserType(),
                            batch.parserServiceConfigId(),
                            batch.parserFallbackPolicy(),
                            batch.parserConfigSnapshot()));
            ParsedDocument document = parseResult.document();
            if (document.isEmpty()) {
                throw new DocumentParsingException(
                        new IllegalArgumentException("document has no extractable text"));
            }

            stage = "CHUNKING";
            requireLease(leaseOwned);
            jobRepository.updateStage(job, stage);
            List<DocumentChunk> chunks = chunkingService.chunk(
                    document,
                    parameters.toChunkingRequest());
            if (chunks.isEmpty()) {
                throw new DocumentParsingException(
                        new IllegalArgumentException("document has no extractable chunks"));
            }

            List<PreviewItemDraft> items;
            int qaPairCount;
            if (parameters.isQaMode()) {
                stage = "QA_EXTRACTING";
                jobRepository.updateStage(job, stage);
                items = createQaPreview(
                        chunks,
                        parameters.qaModelConfigId(),
                        leaseOwned);
                qaPairCount = Math.toIntExact(items.stream()
                        .filter(item -> "VALID".equals(item.validationStatus()))
                        .count());
            } else {
                items = createChunkPreview(chunks);
                qaPairCount = 0;
            }

            stage = "WRITING";
            requireLease(leaseOwned);
            jobRepository.updateStage(job, stage);
            importRepository.savePreviewItems(job, items);
            if (items.stream().anyMatch(item -> "FAILED".equals(item.validationStatus()))) {
                importRepository.failPreviewFile(
                        job,
                        "QA_EXTRACTING",
                        "部分问答对提取失败");
                jobRepository.fail(job, "QA_EXTRACTING", "部分问答对提取失败");
                return;
            }
            importRepository.completePreviewFile(job, items.size(), qaPairCount);
            jobRepository.complete(job);
        } catch (CancellationException exception) {
            return;
        } catch (DocumentParsingException exception) {
            fail(job, "PARSING", "文档内容无法解析", leaseOwned);
        } catch (ObjectStorageException exception) {
            fail(job, "PARSING", "暂存文件暂时无法读取", leaseOwned);
        } catch (RuntimeException exception) {
            fail(job, stage, safeSummary(stage), leaseOwned);
        }
    }

    /**
     * 将分片转换为普通分块预览。
     *
     * @param chunks 文档分片
     * @return 分块预览项
     */
    private List<PreviewItemDraft> createChunkPreview(List<DocumentChunk> chunks) {
        return chunks.stream()
                .map(chunk -> new PreviewItemDraft(
                        "CHUNK",
                        chunk.position() + 1,
                        chunk.position() + 1,
                        blankToNull(chunk.headingPath()),
                        chunk.pageNumber(),
                        chunk.tokenCount(),
                        chunk.content(),
                        null,
                        null,
                        null,
                        "VALID",
                        null))
                .toList();
    }

    /**
     * 按来源分片生成问答对预览，并保留无效项来源。
     *
     * @param chunks 来源分片
     * @param modelConfigId 对话模型主键
     * @param leaseOwned 租约状态
     * @return 问答对预览项
     */
    private List<PreviewItemDraft> createQaPreview(
            List<DocumentChunk> chunks,
            long modelConfigId,
            BooleanSupplier leaseOwned) {
        List<PreviewItemDraft> items = new ArrayList<>();
        int itemNumber = 1;
        for (DocumentChunk chunk : chunks) {
            requireLease(leaseOwned);
            String excerpt = excerpt(chunk.content());
            int sourceTokenCount = tokenCounter.count(chunk.content());
            KnowledgeQaExtractor.ExtractionResult result;
            try {
                result = qaExtractor.extract(modelConfigId, chunk.content());
            } catch (KnowledgeQaExtractor.QaExtractionException exception) {
                items.add(new PreviewItemDraft(
                        "QA",
                        itemNumber++,
                        chunk.position() + 1,
                        blankToNull(chunk.headingPath()),
                        chunk.pageNumber(),
                        sourceTokenCount,
                        chunk.content(),
                        null,
                        null,
                        excerpt,
                        "FAILED",
                        "问答对提取失败，请求标识：" + exception.requestId()));
                continue;
            }
            for (KnowledgeQaExtractor.QaPair pair : result.pairs()) {
                items.add(new PreviewItemDraft(
                        "QA",
                        itemNumber++,
                        chunk.position() + 1,
                        blankToNull(chunk.headingPath()),
                        chunk.pageNumber(),
                        sourceTokenCount,
                        chunk.content(),
                        pair.question(),
                        pair.answer(),
                        excerpt,
                        "VALID",
                        null));
            }
            for (int index = 0; index < result.invalidItemCount(); index++) {
                items.add(new PreviewItemDraft(
                        "QA",
                        itemNumber++,
                        chunk.position() + 1,
                        blankToNull(chunk.headingPath()),
                        chunk.pageNumber(),
                        sourceTokenCount,
                        chunk.content(),
                        null,
                        null,
                        excerpt,
                        "FAILED",
                        "模型返回的问答项缺少问题或答案，请求标识：" + result.requestId()));
            }
            if (result.pairs().isEmpty() && result.invalidItemCount() == 0) {
                items.add(new PreviewItemDraft(
                        "QA",
                        itemNumber++,
                        chunk.position() + 1,
                        blankToNull(chunk.headingPath()),
                        chunk.pageNumber(),
                        sourceTokenCount,
                        chunk.content(),
                        null,
                        null,
                        excerpt,
                        "EMPTY_QA",
                        "该来源分片未提取到问答对"));
            }
        }
        return List.copyOf(items);
    }

    /**
     * 同时记录文件和任务失败。
     *
     * @param job 当前任务
     * @param stage 失败阶段
     * @param summary 脱敏错误摘要
     * @param leaseOwned 租约状态
     */
    private void fail(
            ImportJob job,
            String stage,
            String summary,
            BooleanSupplier leaseOwned) {
        if (!leaseOwned.getAsBoolean()) {
            return;
        }
        importRepository.failPreviewFile(job, stage, summary);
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

    /**
     * 返回阶段对应的稳定错误摘要。
     *
     * @param stage 当前阶段
     * @return 脱敏摘要
     */
    private String safeSummary(String stage) {
        return switch (stage) {
            case "QA_EXTRACTING" -> "问答对提取失败";
            case "WRITING" -> "预览结果保存失败";
            default -> "知识预览处理失败";
        };
    }

    /**
     * 截取原文来源摘要。
     *
     * @param content 原文
     * @return 安全长度摘要
     */
    private String excerpt(String content) {
        String value = content == null ? "" : content.strip();
        if (value.length() <= MAX_SOURCE_EXCERPT_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_SOURCE_EXCERPT_LENGTH);
    }

    /**
     * 将空白值转换为空。
     *
     * @param value 原值
     * @return 可选文本
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
