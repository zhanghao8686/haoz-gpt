package com.haozgpt.module.knowledge.service;

import com.haozgpt.ai.core.model.ChatMessage;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.Citation;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchRequest;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchResult;
import com.haozgpt.module.knowledge.document.Cl100kTokenCounter;
import com.haozgpt.module.knowledge.document.DocumentChunk;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.ActiveChunkIndexInput;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.ActiveChunkRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.DocumentRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.OpenKnowledgeJobRecord;
import com.haozgpt.vector.core.model.VectorRecord;
import com.haozgpt.vector.core.port.VectorStore;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeOpenApiService {

    private static final String VECTOR_NAMESPACE = "KNOWLEDGE";

    private final KnowledgeRepository repository;
    private final KnowledgeRetrievalApi retrievalApi;
    private final KnowledgeModelInvoker modelInvoker;
    private final VectorStore vectorStore;
    private final Cl100kTokenCounter tokenCounter;

    /**
     * 创建知识库开放能力服务。
     *
     * @param repository 知识仓储
     * @param retrievalApi 知识检索接口
     * @param modelInvoker 知识模型调用器
     * @param vectorStore 向量存储端口
     * @param tokenCounter Token 计数器
     */
    public KnowledgeOpenApiService(
            KnowledgeRepository repository,
            KnowledgeRetrievalApi retrievalApi,
            KnowledgeModelInvoker modelInvoker,
            VectorStore vectorStore,
            Cl100kTokenCounter tokenCounter) {
        this.repository = repository;
        this.retrievalApi = retrievalApi;
        this.modelInvoker = modelInvoker;
        this.vectorStore = vectorStore;
        this.tokenCounter = tokenCounter;
    }

    /**
     * 查询一条知识处理任务。
     *
     * @param taskId 任务主键
     * @return 任务视图
     */
    public TaskView getTask(long taskId) {
        OpenKnowledgeJobRecord record = repository.findOpenKnowledgeJob(taskId)
                .orElseThrow(() -> notFound(
                        "knowledge-task-not-found",
                        "知识任务不存在",
                        "知识任务不存在"));
        return new TaskView(
                record.id(),
                record.knowledgeBaseId(),
                record.documentId(),
                record.jobType(),
                record.status(),
                record.stage(),
                record.attemptCount(),
                record.errorSummary(),
                record.updatedAt());
    }

    /**
     * 查询文档所属知识库。
     *
     * @param documentId 文档主键
     * @return 知识库主键
     */
    public long getDocumentKnowledgeBaseId(long documentId) {
        return requireDocument(documentId).knowledgeBaseId();
    }

    /**
     * 查询文档活动版本的全部分片。
     *
     * @param documentId 文档主键
     * @return 分片列表
     */
    public List<ChunkView> listChunks(long documentId) {
        requireAvailableDocument(documentId);
        return repository.findActiveChunks(documentId).stream()
                .map(this::toView)
                .toList();
    }

    /**
     * 替换文档活动版本的手工分片并同步刷新该文档向量。
     *
     * @param documentId 文档主键
     * @param commands 新分片
     * @return 更新后的分片
     */
    @Transactional
    public List<ChunkView> replaceChunks(
            long documentId,
            List<ChunkCommand> commands) {
        DocumentRecord document = requireAvailableDocument(documentId);
        if (commands == null || commands.isEmpty() || commands.size() > 500) {
            throw invalid("分片数量必须在 1 到 500 之间");
        }
        List<DocumentChunk> chunks = IntStream.range(0, commands.size())
                .mapToObj(index -> toChunk(index, commands.get(index)))
                .toList();
        List<Long> oldRecordIds =
                repository.findActiveDocumentVectorRecordIds(documentId);
        vectorStore.deleteRecords(
                VECTOR_NAMESPACE,
                document.knowledgeBaseId(),
                oldRecordIds);
        repository.replaceChunks(
                documentId,
                document.activeIndexVersion(),
                chunks);
        List<ActiveChunkIndexInput> inputs =
                repository.findActiveChunkIndexInputs(documentId);
        if (!inputs.isEmpty()) {
            long modelConfigId = inputs.getFirst().modelConfigId();
            if (inputs.stream().anyMatch(
                    input -> input.modelConfigId() != modelConfigId
                            || input.indexVersion()
                                    != document.activeIndexVersion())) {
                throw new IllegalStateException("文档活动索引包含不一致的模型或版本");
            }
            List<List<Double>> vectors = modelInvoker.embed(
                    modelConfigId,
                    inputs.stream().map(ActiveChunkIndexInput::text).toList());
            vectorStore.upsert(IntStream.range(0, inputs.size())
                    .mapToObj(index -> new VectorRecord(
                            VECTOR_NAMESPACE,
                            document.knowledgeBaseId(),
                            inputs.get(index).recordId(),
                            document.activeIndexVersion(),
                            modelConfigId,
                            vectors.get(index)))
                    .toList());
        }
        return repository.findActiveChunks(documentId).stream()
                .map(this::toView)
                .toList();
    }

    /**
     * 删除文档活动版本的全部分片和向量。
     *
     * @param documentId 文档主键
     */
    @Transactional
    public void deleteChunks(long documentId) {
        DocumentRecord document = requireAvailableDocument(documentId);
        List<Long> recordIds =
                repository.findActiveDocumentVectorRecordIds(documentId);
        repository.deleteActiveChunks(documentId);
        vectorStore.deleteRecords(
                VECTOR_NAMESPACE,
                document.knowledgeBaseId(),
                recordIds);
    }

    /**
     * 在一个知识库内执行开放检索。
     *
     * @param knowledgeBaseId 知识库主键
     * @param command 检索命令
     * @return 检索结果
     */
    public SearchResult search(long knowledgeBaseId, SearchCommand command) {
        Objects.requireNonNull(command, "检索命令不能为空");
        return retrievalApi.search(new SearchRequest(
                List.of(knowledgeBaseId),
                command.query(),
                command.mode(),
                command.rerankModelConfigId(),
                command.minimumRelevance(),
                command.citationTokenBudget(),
                List.of(),
                command.topK(),
                "SCORE",
                java.util.Map.of()));
    }

    /**
     * 检索知识并使用指定对话模型生成完整回答。
     *
     * @param knowledgeBaseId 知识库主键
     * @param command 问答命令
     * @return 完整回答
     */
    public AnswerView answer(long knowledgeBaseId, AnswerCommand command) {
        SearchResult result = search(
                knowledgeBaseId,
                new SearchCommand(
                        command.query(),
                        command.mode(),
                        command.rerankModelConfigId(),
                        command.minimumRelevance(),
                        command.citationTokenBudget(),
                        command.topK()));
        if (result.citations().isEmpty()) {
            return new AnswerView(
                    "知识库中未检索到足够信息。",
                    true,
                    List.of(),
                    command.requestId(),
                    command.traceId());
        }
        String context = IntStream.range(0, result.citations().size())
                .mapToObj(index -> citationContext(index + 1, result.citations().get(index)))
                .collect(java.util.stream.Collectors.joining("\n\n"));
        String systemPrompt = """
                你是知识库问答助手。只能依据给定资料回答。
                资料不足时必须明确说明，不得补造事实。
                回答保持简洁，并使用 [1]、[2] 标明依据。

                %s
                """.formatted(context);
        String answer = modelInvoker.chat(
                command.chatModelConfigId(),
                List.of(
                        new ChatMessage("system", systemPrompt),
                        new ChatMessage("user", command.query())))
                .content();
        return new AnswerView(
                answer,
                result.insufficient(),
                result.citations(),
                command.requestId(),
                command.traceId());
    }

    /**
     * 将开放分片命令转换为完整分片。
     *
     * @param position 分片位置
     * @param command 分片命令
     * @return 文档分片
     */
    private DocumentChunk toChunk(int position, ChunkCommand command) {
        if (command == null
                || command.content() == null
                || command.content().isBlank()
                || command.content().length() > 20000
                || command.headingPath() != null
                        && command.headingPath().length() > 1000
                || command.pageNumber() != null
                        && command.pageNumber() <= 0) {
            throw invalid("分片标题、页码或正文无效");
        }
        String content = command.content().trim();
        int tokenCount = tokenCounter.count(content);
        if (tokenCount <= 0 || tokenCount > 3000) {
            throw invalid("单个分片 Token 数必须在 1 到 3000 之间");
        }
        return new DocumentChunk(
                position,
                command.headingPath(),
                command.pageNumber(),
                content,
                tokenCount);
    }

    /**
     * 查询可手工维护分片的活动文档。
     *
     * @param documentId 文档主键
     * @return 文档记录
     */
    private DocumentRecord requireAvailableDocument(long documentId) {
        DocumentRecord document = requireDocument(documentId);
        if (!"AVAILABLE".equals(document.processingStatus())
                || document.activeIndexVersion() == null) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "knowledge-chunk-conflict",
                    "知识分片暂时无法修改",
                    "只有已完成索引的文档可以修改分片");
        }
        return document;
    }

    /**
     * 查询必须存在的文档。
     *
     * @param documentId 文档主键
     * @return 文档记录
     */
    private DocumentRecord requireDocument(long documentId) {
        try {
            return repository.findDocument(documentId);
        } catch (IllegalArgumentException exception) {
            throw notFound(
                    "knowledge-document-not-found",
                    "知识文档不存在",
                    "知识文档不存在");
        }
    }

    /**
     * 转换活动分片视图。
     *
     * @param record 分片记录
     * @return 分片视图
     */
    private ChunkView toView(ActiveChunkRecord record) {
        return new ChunkView(
                record.id(),
                record.documentId(),
                record.indexVersion(),
                record.position(),
                record.headingPath(),
                record.pageNumber(),
                record.content(),
                record.tokenCount());
    }

    /**
     * 将引用格式化为受限模型上下文。
     *
     * @param number 引用序号
     * @param citation 引用
     * @return 模型上下文
     */
    private String citationContext(int number, Citation citation) {
        return "[%d] 文件：%s\n路径：%s\n内容：%s".formatted(
                number,
                citation.documentName(),
                citation.headingPath() == null ? "未标注" : citation.headingPath(),
                citation.content());
    }

    /**
     * 创建输入校验错误。
     *
     * @param detail 错误说明
     * @return 输入错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "open-knowledge-invalid",
                "知识开放请求无效",
                detail);
    }

    /**
     * 创建资源不存在错误。
     *
     * @param type 稳定错误类型
     * @param title 错误标题
     * @param detail 错误说明
     * @return 不存在错误
     */
    private HaozGptProblemException notFound(
            String type,
            String title,
            String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                type,
                title,
                detail);
    }

    public record TaskView(
            long id,
            long knowledgeBaseId,
            long documentId,
            String jobType,
            String status,
            String stage,
            int attemptCount,
            String errorSummary,
            Instant updatedAt) {
    }

    public record ChunkCommand(
            String headingPath,
            Integer pageNumber,
            String content) {
    }

    public record ChunkView(
            long id,
            long documentId,
            long indexVersion,
            int position,
            String headingPath,
            Integer pageNumber,
            String content,
            int tokenCount) {
    }

    public record SearchCommand(
            String query,
            String mode,
            Long rerankModelConfigId,
            Double minimumRelevance,
            Integer citationTokenBudget,
            Integer topK) {
    }

    public record AnswerCommand(
            String query,
            long chatModelConfigId,
            String mode,
            Long rerankModelConfigId,
            Double minimumRelevance,
            Integer citationTokenBudget,
            Integer topK,
            String requestId,
            String traceId) {
    }

    public record AnswerView(
            String answer,
            boolean insufficient,
            List<Citation> citations,
            String requestId,
            String traceId) {

        /**
         * 固化引用列表。
         */
        public AnswerView {
            citations = citations == null ? List.of() : List.copyOf(citations);
        }
    }
}
