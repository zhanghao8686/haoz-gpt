package com.haozgpt.module.knowledge.service;

import com.haozgpt.ai.core.model.RerankItem;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository.ActiveIndex;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository.ChunkCandidate;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository.ChunkDetail;
import com.haozgpt.module.knowledge.retrieval.CitationBudget;
import com.haozgpt.module.knowledge.retrieval.RrfFusion;
import com.haozgpt.vector.core.model.VectorSearchRequest;
import com.haozgpt.vector.core.port.VectorStore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeRetrievalService implements KnowledgeRetrievalApi {

    private static final int CANDIDATE_LIMIT = 30;
    private static final int RERANK_LIMIT = 20;

    private final KnowledgeIndexRepository repository;
    private final KnowledgeModelInvoker modelInvoker;
    private final VectorStore vectorStore;
    private final RrfFusion rrfFusion = new RrfFusion();
    private final CitationBudget citationBudget = new CitationBudget();

    /**
     * 创建知识检索服务。
     *
     * @param repository 索引仓储
     * @param modelInvoker 模型调用器
     * @param vectorStore 向量存储端口
     */
    public KnowledgeRetrievalService(
            KnowledgeIndexRepository repository,
            KnowledgeModelInvoker modelInvoker,
            VectorStore vectorStore) {
        this.repository = repository;
        this.modelInvoker = modelInvoker;
        this.vectorStore = vectorStore;
    }

    /**
     * 执行语义、关键词或混合检索并按 Token 预算返回引用。
     *
     * @param request 检索请求
     * @return 可定位引用
     */
    @Override
    public SearchResult search(SearchRequest request) {
        List<ActiveIndex> activeIndexes =
                repository.findActiveIndexes(request.knowledgeBaseIds());
        if (activeIndexes.size() != request.knowledgeBaseIds().size()) {
            throw new IllegalArgumentException("所选知识库尚未完成索引");
        }
        long modelConfigId = activeIndexes.getFirst().modelConfigId();
        if (activeIndexes.stream().anyMatch(index -> index.modelConfigId() != modelConfigId)) {
            throw new IllegalArgumentException("所选知识库必须使用相同 Embedding 模型");
        }

        List<ChunkCandidate> semantic = request.mode().equals("KEYWORD")
                ? List.of()
                : semanticCandidates(activeIndexes, modelConfigId, request.queries());
        List<ChunkCandidate> keyword = request.mode().equals("SEMANTIC")
                ? List.of()
                : keywordCandidates(request.knowledgeBaseIds(), request.queries());
        List<ScoredCandidate> ranked = rank(request.mode(), semantic, keyword);
        if (ranked.isEmpty()) {
            return new SearchResult(true, List.of());
        }

        Map<Long, ChunkDetail> details = repository.findChunkDetails(
                        ranked.stream().map(ScoredCandidate::chunkId).toList())
                .stream()
                .collect(Collectors.toMap(ChunkDetail::chunkId, Function.identity()));
        ranked = ranked.stream().filter(candidate -> details.containsKey(candidate.chunkId())).toList();
        if (request.rerankModelConfigId() != null) {
            ranked = rerank(request, ranked, details);
        } else if ("SEMANTIC".equals(request.mode())
                && request.minimumRelevance() != null) {
            ranked = ranked.stream()
                    .filter(candidate -> candidate.semanticScore() != null
                            && candidate.semanticScore() >= request.minimumRelevance())
                    .toList();
        }

        List<CitationBudget.CitationCandidate> selected = citationBudget.select(
                ranked.stream()
                        .map(candidate -> new CitationBudget.CitationCandidate(
                                candidate.chunkId(),
                                details.get(candidate.chunkId()).tokenCount()))
                        .toList(),
                request.citationTokenBudget());
        Map<Long, ScoredCandidate> scores = ranked.stream().collect(Collectors.toMap(
                ScoredCandidate::chunkId,
                Function.identity(),
                (left, right) -> left,
                LinkedHashMap::new));
        List<Citation> citations = selected.stream()
                .map(candidate -> toCitation(
                        details.get(candidate.chunkId()),
                        scores.get(candidate.chunkId())))
                .toList();
        return new SearchResult(citations.isEmpty(), citations);
    }

    /**
     * 调用向量存储并将多索引命中按分片取最高语义分数。
     *
     * @param activeIndexes 活动索引
     * @param modelConfigId Embedding 模型配置主键
     * @param queries 原问题和可选补全问题
     * @return 语义候选
     */
    private List<ChunkCandidate> semanticCandidates(
            List<ActiveIndex> activeIndexes,
            long modelConfigId,
            List<String> queries) {
        List<List<Double>> queryVectors = modelInvoker.embed(modelConfigId, queries);
        Map<Long, Double> scoreByRecordId = new HashMap<>();
        for (List<Double> queryVector : queryVectors) {
            for (ActiveIndex activeIndex : activeIndexes) {
                vectorStore.search(new VectorSearchRequest(
                                "KNOWLEDGE",
                                activeIndex.knowledgeBaseId(),
                                activeIndex.indexVersion(),
                                queryVector,
                                CANDIDATE_LIMIT))
                        .forEach(hit -> scoreByRecordId.merge(
                                hit.recordId(),
                                hit.similarity(),
                                Math::max));
            }
        }
        Map<Long, Double> scoreByChunkId = new HashMap<>();
        repository.mapSemanticCandidates(List.copyOf(scoreByRecordId.keySet()))
                .forEach(reference -> scoreByChunkId.merge(
                        reference.chunkId(),
                        scoreByRecordId.get(reference.recordId()),
                        Math::max));
        return scoreByChunkId.entrySet().stream()
                .map(entry -> new ChunkCandidate(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingDouble(ChunkCandidate::score)
                        .reversed()
                        .thenComparingLong(ChunkCandidate::chunkId))
                .limit(CANDIDATE_LIMIT)
                .toList();
    }

    /**
     * 使用原问题和可选补全问题执行关键词召回，并按分片保留最高分。
     *
     * @param knowledgeBaseIds 知识库主键
     * @param queries 检索词
     * @return 关键词候选
     */
    private List<ChunkCandidate> keywordCandidates(
            List<Long> knowledgeBaseIds,
            List<String> queries) {
        Map<Long, Double> scores = new HashMap<>();
        for (String query : queries) {
            repository.searchKeyword(knowledgeBaseIds, query, CANDIDATE_LIMIT)
                    .forEach(candidate -> scores.merge(
                            candidate.chunkId(),
                            candidate.score(),
                            Math::max));
        }
        return scores.entrySet().stream()
                .map(entry -> new ChunkCandidate(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingDouble(ChunkCandidate::score)
                        .reversed()
                        .thenComparingLong(ChunkCandidate::chunkId))
                .limit(CANDIDATE_LIMIT)
                .toList();
    }

    /**
     * 根据检索模式生成统一候选排序。
     *
     * @param mode 检索模式
     * @param semantic 语义候选
     * @param keyword 关键词候选
     * @return 统一候选
     */
    private List<ScoredCandidate> rank(
            String mode,
            List<ChunkCandidate> semantic,
            List<ChunkCandidate> keyword) {
        if ("SEMANTIC".equals(mode)) {
            return semantic.stream()
                    .map(candidate -> new ScoredCandidate(
                            candidate.chunkId(),
                            candidate.score(),
                            null,
                            null,
                            null,
                            "SEMANTIC"))
                    .toList();
        }
        if ("KEYWORD".equals(mode)) {
            return keyword.stream()
                    .map(candidate -> new ScoredCandidate(
                            candidate.chunkId(),
                            null,
                            candidate.score(),
                            null,
                            null,
                            "KEYWORD"))
                    .toList();
        }
        return rrfFusion.fuse(
                        semantic.stream()
                                .map(candidate -> new RrfFusion.RankedCandidate(
                                        candidate.chunkId(),
                                        candidate.score()))
                                .toList(),
                        keyword.stream()
                                .map(candidate -> new RrfFusion.RankedCandidate(
                                        candidate.chunkId(),
                                        candidate.score()))
                                .toList())
                .stream()
                .map(candidate -> new ScoredCandidate(
                        candidate.chunkId(),
                        candidate.semanticScore(),
                        candidate.keywordScore(),
                        candidate.rrfScore(),
                        null,
                        "RRF"))
                .toList();
    }

    /**
     * 使用原问题重排前二十条候选，并应用可选最低相关度。
     *
     * @param request 检索请求
     * @param candidates 当前候选
     * @param details 分片详情
     * @return Rerank 排序结果
     */
    private List<ScoredCandidate> rerank(
            SearchRequest request,
            List<ScoredCandidate> candidates,
            Map<Long, ChunkDetail> details) {
        List<ScoredCandidate> inputs =
                candidates.stream().limit(RERANK_LIMIT).toList();
        List<RerankItem> reranked = modelInvoker.rerank(
                request.rerankModelConfigId(),
                request.query(),
                inputs.stream()
                        .map(candidate -> details.get(candidate.chunkId()).content())
                        .toList());
        List<ScoredCandidate> result = new ArrayList<>();
        for (RerankItem item : reranked) {
            ScoredCandidate original = inputs.get(item.index());
            if (request.minimumRelevance() == null
                    || item.score() >= request.minimumRelevance()) {
                result.add(original.withRerankScore(item.score()));
            }
        }
        result.sort(Comparator.comparing(ScoredCandidate::rerankScore)
                .reversed()
                .thenComparingLong(ScoredCandidate::chunkId));
        return List.copyOf(result);
    }

    /**
     * 将分片和评分转换为公开引用。
     *
     * @param detail 分片详情
     * @param score 评分详情
     * @return 公开引用
     */
    private Citation toCitation(ChunkDetail detail, ScoredCandidate score) {
        return new Citation(
                detail.documentId(),
                detail.documentName(),
                detail.headingPath(),
                detail.chunkId(),
                detail.content(),
                detail.position(),
                detail.tokenCount(),
                detail.indexVersion(),
                score.semanticScore(),
                score.keywordScore(),
                score.rrfScore(),
                score.rerankScore(),
                score.finalScoreType(),
                detail.pageNumber(),
                detail.position() + 1,
                "CONTENT",
                null,
                null);
    }

    private record ScoredCandidate(
            long chunkId,
            Double semanticScore,
            Double keywordScore,
            Double rrfScore,
            Double rerankScore,
            String finalScoreType) {

        /**
         * 复制候选并附加 Rerank 分数。
         *
         * @param score Rerank 分数
         * @return 重排候选
         */
        private ScoredCandidate withRerankScore(double score) {
            return new ScoredCandidate(
                    chunkId,
                    semanticScore,
                    keywordScore,
                    rrfScore,
                    score,
                    "RERANK");
        }
    }
}
