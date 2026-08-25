package com.haozgpt.module.knowledge.service;

import com.haozgpt.ai.core.model.RerankItem;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.KnowledgeBasePolicy;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.KnowledgeBaseUsage;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.KnowledgeFilter;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeRetrievalService implements KnowledgeRetrievalApi {

    private static final int DEFAULT_CANDIDATE_LIMIT = 30;
    private static final int RERANK_LIMIT = 20;
    private static final KnowledgeBasePolicy DEFAULT_POLICY =
            new KnowledgeBasePolicy(1.0, 0, KnowledgeFilter.empty());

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

        Map<Long, ActiveIndex> activeIndexByKnowledgeBase = activeIndexes.stream()
                .collect(Collectors.toMap(ActiveIndex::knowledgeBaseId, Function.identity()));
        int candidateLimit = Math.max(
                DEFAULT_CANDIDATE_LIMIT,
                request.topK() == null ? 0 : request.topK());
        List<List<Double>> queryVectors = request.mode().equals("KEYWORD")
                ? List.of()
                : modelInvoker.embed(modelConfigId, request.queries());
        Map<Long, List<ChunkCandidate>> semanticByKnowledgeBase = new LinkedHashMap<>();
        Map<Long, List<ChunkCandidate>> keywordByKnowledgeBase = new LinkedHashMap<>();
        Set<Long> candidateChunkIds = new LinkedHashSet<>();
        for (long knowledgeBaseId : request.knowledgeBaseIds()) {
            KnowledgeFilter filter = policyFor(request, knowledgeBaseId).filter();
            List<ChunkCandidate> semantic = request.mode().equals("KEYWORD")
                    ? List.of()
                    : semanticCandidates(
                            activeIndexByKnowledgeBase.get(knowledgeBaseId),
                            queryVectors,
                            filter,
                            candidateLimit);
            List<ChunkCandidate> keyword = request.mode().equals("SEMANTIC")
                    ? List.of()
                    : keywordCandidates(
                            knowledgeBaseId,
                            request.queries(),
                            filter,
                            candidateLimit);
            semanticByKnowledgeBase.put(knowledgeBaseId, semantic);
            keywordByKnowledgeBase.put(knowledgeBaseId, keyword);
            semantic.stream().map(ChunkCandidate::chunkId).forEach(candidateChunkIds::add);
            keyword.stream().map(ChunkCandidate::chunkId).forEach(candidateChunkIds::add);
        }

        Map<Long, ChunkDetail> details = repository.findChunkDetails(
                        List.copyOf(candidateChunkIds))
                .stream()
                .collect(Collectors.toMap(ChunkDetail::chunkId, Function.identity()));
        Map<Long, Integer> retrievedCounts = new LinkedHashMap<>();
        List<ScoredCandidate> ranked = new ArrayList<>();
        for (long knowledgeBaseId : request.knowledgeBaseIds()) {
            KnowledgeFilter filter = policyFor(request, knowledgeBaseId).filter();
            List<ChunkCandidate> semantic = filterCandidates(
                    semanticByKnowledgeBase.get(knowledgeBaseId),
                    details,
                    knowledgeBaseId,
                    filter);
            List<ChunkCandidate> keyword = filterCandidates(
                    keywordByKnowledgeBase.get(knowledgeBaseId),
                    details,
                    knowledgeBaseId,
                    filter);
            List<ScoredCandidate> knowledgeBaseCandidates =
                    rank(knowledgeBaseId, request.mode(), semantic, keyword);
            retrievedCounts.put(knowledgeBaseId, knowledgeBaseCandidates.size());
            ranked.addAll(knowledgeBaseCandidates);
        }
        ranked = sortCandidates(request, ranked);
        if (request.rerankModelConfigId() != null) {
            ranked = rerank(request, ranked, details);
        } else if ("SEMANTIC".equals(request.mode())
                && request.minimumRelevance() != null) {
            ranked = ranked.stream()
                    .filter(candidate -> candidate.semanticScore() != null
                            && candidate.semanticScore() >= request.minimumRelevance())
                    .toList();
        }
        ranked = sortCandidates(request, ranked);
        List<ScoredCandidate> hits = List.copyOf(ranked);
        if (request.topK() != null) {
            ranked = ranked.stream().limit(request.topK()).toList();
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
        List<KnowledgeBaseUsage> usages =
                buildUsages(request, retrievedCounts, hits, selected, scores);
        return new SearchResult(citations.isEmpty(), citations, usages);
    }

    /**
     * 调用一个知识库的向量存储并将多索引命中按分片取最高语义分数。
     *
     * @param activeIndex 活动索引
     * @param queryVectors 原问题和可选补全问题的向量
     * @param filter 文档过滤条件
     * @param candidateLimit 候选上限
     * @return 语义候选
     */
    private List<ChunkCandidate> semanticCandidates(
            ActiveIndex activeIndex,
            List<List<Double>> queryVectors,
            KnowledgeFilter filter,
            int candidateLimit) {
        List<Long> allowedRecordIds = filter.documentIds().isEmpty()
                        && filter.fileNames().isEmpty()
                ? null
                : repository.findFilterRecordIds(
                        activeIndex.knowledgeBaseId(),
                        activeIndex.indexVersion(),
                        filter.documentIds(),
                        filter.fileNames());
        if (allowedRecordIds != null && allowedRecordIds.isEmpty()) {
            return List.of();
        }
        Map<Long, Double> scoreByRecordId = new LinkedHashMap<>();
        for (List<Double> queryVector : queryVectors) {
            vectorStore.search(new VectorSearchRequest(
                            "KNOWLEDGE",
                            activeIndex.knowledgeBaseId(),
                            activeIndex.indexVersion(),
                            queryVector,
                            candidateLimit,
                            allowedRecordIds))
                    .forEach(hit -> scoreByRecordId.merge(
                            hit.recordId(),
                            hit.similarity(),
                            Math::max));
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
                .limit(candidateLimit)
                .toList();
    }

    /**
     * 使用原问题和可选补全问题执行关键词召回，并按分片保留最高分。
     *
     * @param knowledgeBaseId 知识库主键
     * @param queries 检索词
     * @param filter 文档过滤条件
     * @param candidateLimit 候选上限
     * @return 关键词候选
     */
    private List<ChunkCandidate> keywordCandidates(
            long knowledgeBaseId,
            List<String> queries,
            KnowledgeFilter filter,
            int candidateLimit) {
        Map<Long, Double> scores = new HashMap<>();
        for (String query : queries) {
            repository.searchKeyword(
                            List.of(knowledgeBaseId),
                            query,
                            candidateLimit,
                            filter.documentIds(),
                            filter.fileNames())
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
                .limit(candidateLimit)
                .toList();
    }

    /**
     * 按知识库策略过滤不属于当前知识库、文档或文件名的候选。
     *
     * @param candidates 原始候选
     * @param details 分片详情
     * @param knowledgeBaseId 当前知识库主键
     * @param filter 过滤条件
     * @return 过滤后的候选
     */
    private List<ChunkCandidate> filterCandidates(
            List<ChunkCandidate> candidates,
            Map<Long, ChunkDetail> details,
            long knowledgeBaseId,
            KnowledgeFilter filter) {
        return candidates.stream()
                .filter(candidate -> {
                    ChunkDetail detail = details.get(candidate.chunkId());
                    return detail != null
                            && (detail.knowledgeBaseId() == 0
                                    || detail.knowledgeBaseId() == knowledgeBaseId)
                            && matchesFilter(detail, filter);
                })
                .toList();
    }

    /**
     * 判断分片是否同时满足文档主键和文件名过滤条件。
     *
     * @param detail 分片详情
     * @param filter 过滤条件
     * @return 是否保留
     */
    private boolean matchesFilter(ChunkDetail detail, KnowledgeFilter filter) {
        return (filter.documentIds().isEmpty()
                        || filter.documentIds().contains(detail.documentId()))
                && (filter.fileNames().isEmpty()
                        || filter.fileNames().contains(detail.documentName()));
    }

    /**
     * 根据检索模式生成统一候选排序。
     *
     * @param knowledgeBaseId 知识库主键
     * @param mode 检索模式
     * @param semantic 语义候选
     * @param keyword 关键词候选
     * @return 统一候选
     */
    private List<ScoredCandidate> rank(
            long knowledgeBaseId,
            String mode,
            List<ChunkCandidate> semantic,
            List<ChunkCandidate> keyword) {
        if ("SEMANTIC".equals(mode)) {
            List<ScoredCandidate> result = new ArrayList<>();
            for (int index = 0; index < semantic.size(); index++) {
                ChunkCandidate candidate = semantic.get(index);
                result.add(new ScoredCandidate(
                        candidate.chunkId(),
                        knowledgeBaseId,
                        candidate.score(),
                        null,
                        null,
                        null,
                        "SEMANTIC",
                        index + 1));
            }
            return List.copyOf(result);
        }
        if ("KEYWORD".equals(mode)) {
            List<ScoredCandidate> result = new ArrayList<>();
            for (int index = 0; index < keyword.size(); index++) {
                ChunkCandidate candidate = keyword.get(index);
                result.add(new ScoredCandidate(
                        candidate.chunkId(),
                        knowledgeBaseId,
                        null,
                        candidate.score(),
                        null,
                        null,
                        "KEYWORD",
                        index + 1));
            }
            return List.copyOf(result);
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
                        knowledgeBaseId,
                        candidate.semanticScore(),
                        candidate.keywordScore(),
                        candidate.rrfScore(),
                        null,
                        "RRF",
                        candidate.bestRank()))
                .toList();
    }

    /**
     * 按旧分数排序或优先级加权策略稳定归并多知识库候选。
     *
     * @param request 检索请求
     * @param candidates 待归并候选
     * @return 最终顺序候选
     */
    private List<ScoredCandidate> sortCandidates(
            SearchRequest request,
            List<ScoredCandidate> candidates) {
        Comparator<ScoredCandidate> scoreComparator =
                Comparator.comparingDouble(ScoredCandidate::finalScore)
                        .reversed()
                        .thenComparingInt(candidate -> "RRF".equals(candidate.finalScoreType())
                                ? candidate.bestRank()
                                : Integer.MAX_VALUE)
                        .thenComparingLong(ScoredCandidate::chunkId);
        if ("SCORE".equals(request.sortStrategy())) {
            return candidates.stream().sorted(scoreComparator).toList();
        }
        return candidates.stream()
                .sorted(Comparator
                        .<ScoredCandidate>comparingInt(candidate ->
                                policyFor(request, candidate.knowledgeBaseId()).priority())
                        .reversed()
                        .thenComparing(
                                Comparator.comparingDouble((ScoredCandidate candidate) ->
                                                candidate.finalScore()
                                                        * policyFor(
                                                                        request,
                                                                        candidate
                                                                                .knowledgeBaseId())
                                                                .weight())
                                        .reversed())
                        .thenComparing(scoreComparator))
                .toList();
    }

    /**
     * 读取知识库策略，未配置时使用兼容默认值。
     *
     * @param request 检索请求
     * @param knowledgeBaseId 知识库主键
     * @return 知识库策略
     */
    private KnowledgeBasePolicy policyFor(
            SearchRequest request,
            long knowledgeBaseId) {
        return request.policies().getOrDefault(knowledgeBaseId, DEFAULT_POLICY);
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

    /**
     * 汇总每个知识库的召回、命中、引用和最高分事实。
     *
     * @param request 检索请求
     * @param retrievedCounts 过滤后的召回数量
     * @param hits 阈值和重排后的命中
     * @param selected 最终引用
     * @param scores 最终候选评分
     * @return 库级使用事实
     */
    private List<KnowledgeBaseUsage> buildUsages(
            SearchRequest request,
            Map<Long, Integer> retrievedCounts,
            List<ScoredCandidate> hits,
            List<CitationBudget.CitationCandidate> selected,
            Map<Long, ScoredCandidate> scores) {
        Map<Long, List<ScoredCandidate>> hitsByKnowledgeBase =
                hits.stream().collect(Collectors.groupingBy(
                        ScoredCandidate::knowledgeBaseId));
        Map<Long, Long> citationCounts = selected.stream()
                .map(candidate -> scores.get(candidate.chunkId()))
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.groupingBy(
                        ScoredCandidate::knowledgeBaseId,
                        Collectors.counting()));
        List<KnowledgeBaseUsage> usages = new ArrayList<>();
        for (long knowledgeBaseId : request.knowledgeBaseIds()) {
            List<ScoredCandidate> knowledgeBaseHits =
                    hitsByKnowledgeBase.getOrDefault(knowledgeBaseId, List.of());
            ScoredCandidate maximum = knowledgeBaseHits.stream()
                    .max(Comparator.comparingDouble(ScoredCandidate::finalScore))
                    .orElse(null);
            usages.add(new KnowledgeBaseUsage(
                    knowledgeBaseId,
                    retrievedCounts.getOrDefault(knowledgeBaseId, 0),
                    knowledgeBaseHits.size(),
                    citationCounts.getOrDefault(knowledgeBaseId, 0L).intValue(),
                    maximum == null ? null : maximum.finalScore(),
                    maximum == null ? null : maximum.finalScoreType()));
        }
        return List.copyOf(usages);
    }

    private record ScoredCandidate(
            long chunkId,
            long knowledgeBaseId,
            Double semanticScore,
            Double keywordScore,
            Double rrfScore,
            Double rerankScore,
            String finalScoreType,
            int bestRank) {

        /**
         * 复制候选并附加 Rerank 分数。
         *
         * @param score Rerank 分数
         * @return 重排候选
         */
        private ScoredCandidate withRerankScore(double score) {
            return new ScoredCandidate(
                    chunkId,
                    knowledgeBaseId,
                    semanticScore,
                    keywordScore,
                    rrfScore,
                    score,
                    "RERANK",
                    bestRank);
        }

        /**
         * 返回当前排序口径使用的最终分数。
         *
         * @return 最终分数
         */
        private double finalScore() {
            if (rerankScore != null) {
                return rerankScore;
            }
            if (rrfScore != null) {
                return rrfScore;
            }
            if (semanticScore != null) {
                return semanticScore;
            }
            return keywordScore == null ? 0 : keywordScore;
        }
    }
}
