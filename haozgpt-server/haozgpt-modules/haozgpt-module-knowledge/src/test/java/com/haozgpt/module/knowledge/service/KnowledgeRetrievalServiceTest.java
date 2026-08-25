package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.haozgpt.ai.core.model.RerankItem;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.KnowledgeBasePolicy;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.KnowledgeFilter;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchRequest;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository.ActiveIndex;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository.ChunkCandidate;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository.ChunkDetail;
import com.haozgpt.module.knowledge.repository.KnowledgeIndexRepository.IndexReference;
import com.haozgpt.vector.core.model.VectorSearchHit;
import com.haozgpt.vector.core.port.VectorStore;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class KnowledgeRetrievalServiceTest {

    private final KnowledgeIndexRepository repository = mock(KnowledgeIndexRepository.class);
    private final KnowledgeModelInvoker modelInvoker = mock(KnowledgeModelInvoker.class);
    private final VectorStore vectorStore = mock(VectorStore.class);
    private final KnowledgeRetrievalService service =
            new KnowledgeRetrievalService(repository, modelInvoker, vectorStore);

    /**
     * 验证混合检索未启用 Rerank 时不使用最低相关度过滤 RRF 结果。
     */
    @Test
    void hybridWithoutRerankIgnoresMinimumRelevance() {
        List<Double> queryVector = Collections.nCopies(1024, 0.1);
        when(repository.findActiveIndexes(List.of(7L)))
                .thenReturn(List.of(new ActiveIndex(7L, 3L, 8L)));
        when(modelInvoker.embed(8L, List.of("错误码 E1001")))
                .thenReturn(List.of(queryVector));
        when(vectorStore.search(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(new VectorSearchHit(91L, 0.8, 0.2)));
        when(repository.mapSemanticCandidates(List.of(91L)))
                .thenReturn(List.of(new IndexReference(91L, 11L)));
        when(repository.searchKeyword(
                        List.of(7L), "错误码 E1001", 30, List.of(), List.of()))
                .thenReturn(List.of(new ChunkCandidate(11L, 0.3)));
        when(repository.findChunkDetails(List.of(11L)))
                .thenReturn(List.of(new ChunkDetail(
                        11L,
                        21L,
                        "guide.md",
                        "排错",
                        "错误码 E1001 表示连接失败。",
                        0,
                        12,
                        3L)));

        var result = service.search(new SearchRequest(
                List.of(7L),
                "错误码 E1001",
                "HYBRID",
                null,
                0.95,
                3000,
                List.of()));

        assertThat(result.insufficient()).isFalse();
        assertThat(result.citations()).hasSize(1);
        assertThat(result.citations().getFirst().finalScoreType()).isEqualTo("RRF");
    }

    /**
     * 验证问题优化只增加检索词，原问题和补全问题都会参与召回。
     */
    @Test
    void keepsOriginalQueryAlongsideOptimizedQuery() {
        when(repository.findActiveIndexes(List.of(7L)))
                .thenReturn(List.of(new ActiveIndex(7L, 3L, 8L)));
        when(repository.searchKeyword(
                        List.of(7L), "它怎么配置？", 30, List.of(), List.of()))
                .thenReturn(List.of(new ChunkCandidate(11L, 0.9)));
        when(repository.searchKeyword(
                        List.of(7L),
                        "HaozGPT 如何配置 MinIO？",
                        30,
                        List.of(),
                        List.of()))
                .thenReturn(List.of(new ChunkCandidate(12L, 0.8)));
        when(repository.findChunkDetails(List.of(11L, 12L)))
                .thenReturn(List.of(
                        new ChunkDetail(
                                11L,
                                21L,
                                "quickstart.md",
                                "快速开始",
                                "先准备数据库连接。",
                                0,
                                8,
                                3L),
                        new ChunkDetail(
                                12L,
                                22L,
                                "storage.md",
                                "MinIO",
                                "配置 MinIO Endpoint 和凭证。",
                                1,
                                10,
                                3L)));

        var result = service.search(new SearchRequest(
                List.of(7L),
                "它怎么配置？",
                "KEYWORD",
                null,
                null,
                3000,
                List.of("HaozGPT 如何配置 MinIO？")));

        assertThat(result.citations())
                .extracting(citation -> citation.chunkId())
                .containsExactly(11L, 12L);
        verify(repository).searchKeyword(
                List.of(7L), "它怎么配置？", 30, List.of(), List.of());
        verify(repository).searchKeyword(
                List.of(7L),
                "HaozGPT 如何配置 MinIO？",
                30,
                List.of(),
                List.of());
    }

    /**
     * 验证大于默认候选数的 TopK 会扩大实际召回范围。
     */
    @Test
    void usesConfiguredTopKAsCandidateLimit() {
        when(repository.findActiveIndexes(List.of(11L)))
                .thenReturn(List.of(new ActiveIndex(11L, 3L, 8L)));
        when(repository.searchKeyword(
                        List.of(11L), "发薪日", 60, List.of(), List.of()))
                .thenReturn(List.of());

        service.search(new SearchRequest(
                List.of(11L),
                "发薪日",
                "KEYWORD",
                null,
                null,
                3000,
                List.of(),
                60,
                "SCORE",
                Map.of()));

        verify(repository).searchKeyword(
                List.of(11L), "发薪日", 60, List.of(), List.of());
    }

    /**
     * 验证多知识库先应用过滤，再按优先级和权重归并并限制 TopK。
     */
    @Test
    void mergesFilteredKnowledgeBasesWithPriorityWeightAndUsageFacts() {
        when(repository.findActiveIndexes(List.of(11L, 12L)))
                .thenReturn(List.of(
                        new ActiveIndex(11L, 3L, 8L),
                        new ActiveIndex(12L, 4L, 8L)));
        when(repository.searchKeyword(
                        List.of(11L), "发薪日", 30, List.of(1101L), List.of()))
                .thenReturn(List.of(
                        new ChunkCandidate(101L, 0.9),
                        new ChunkCandidate(102L, 0.8)));
        when(repository.searchKeyword(
                        List.of(12L), "发薪日", 30, List.of(), List.of()))
                .thenReturn(List.of(new ChunkCandidate(201L, 0.7)));
        when(repository.findChunkDetails(List.of(101L, 102L, 201L)))
                .thenReturn(List.of(
                        new ChunkDetail(
                                101L, 1101L, 11L, "薪资政策.md", "发薪",
                                "每月 10 日发薪。", 0, 8, 3L, null),
                        new ChunkDetail(
                                102L, 1102L, 11L, "福利政策.md", "福利",
                                "福利说明。", 0, 6, 3L, null),
                        new ChunkDetail(
                                201L, 1201L, 12L, "员工手册.md", "薪资",
                                "工资按月发放。", 0, 7, 4L, null)));

        var result = service.search(new SearchRequest(
                List.of(11L, 12L),
                "发薪日",
                "KEYWORD",
                null,
                null,
                3000,
                List.of(),
                2,
                "PRIORITY_WEIGHTED",
                Map.of(
                        11L,
                        new KnowledgeBasePolicy(
                                1.0,
                                0,
                                new KnowledgeFilter(List.of(1101L), List.of())),
                        12L,
                        new KnowledgeBasePolicy(
                                2.0,
                                10,
                                KnowledgeFilter.empty()))));

        assertThat(result.citations())
                .extracting(citation -> citation.chunkId())
                .containsExactly(201L, 101L);
        assertThat(result.knowledgeBaseUsages())
                .extracting(
                        usage -> usage.knowledgeBaseId(),
                        usage -> usage.retrievedCount(),
                        usage -> usage.hitCount(),
                        usage -> usage.citationCount())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(11L, 1, 1, 1),
                        org.assertj.core.groups.Tuple.tuple(12L, 1, 1, 1));
    }

    /**
     * 验证文件名过滤会保留匹配分片，并为未命中的知识库记录零值事实。
     */
    @Test
    void filtersByFileNameAndRecordsZeroHitUsage() {
        when(repository.findActiveIndexes(List.of(11L, 12L)))
                .thenReturn(List.of(
                        new ActiveIndex(11L, 3L, 8L),
                        new ActiveIndex(12L, 4L, 8L)));
        when(repository.searchKeyword(
                        List.of(11L),
                        "发薪日",
                        30,
                        List.of(),
                        List.of("薪资政策.md")))
                .thenReturn(List.of(new ChunkCandidate(101L, 0.9)));
        when(repository.searchKeyword(
                        List.of(12L),
                        "发薪日",
                        30,
                        List.of(),
                        List.of("不存在.md")))
                .thenReturn(List.of(new ChunkCandidate(201L, 0.8)));
        when(repository.findChunkDetails(List.of(101L, 201L)))
                .thenReturn(List.of(
                        new ChunkDetail(
                                101L, 1101L, 11L, "薪资政策.md", "发薪",
                                "每月 10 日发薪。", 0, 8, 3L, null),
                        new ChunkDetail(
                                201L, 1201L, 12L, "员工手册.md", "薪资",
                                "工资按月发放。", 0, 7, 4L, null)));

        var result = service.search(new SearchRequest(
                List.of(11L, 12L),
                "发薪日",
                "KEYWORD",
                null,
                null,
                3000,
                List.of(),
                null,
                "SCORE",
                Map.of(
                        11L,
                        new KnowledgeBasePolicy(
                                1.0,
                                0,
                                new KnowledgeFilter(List.of(), List.of("薪资政策.md"))),
                        12L,
                        new KnowledgeBasePolicy(
                                1.0,
                                0,
                                new KnowledgeFilter(List.of(), List.of("不存在.md"))))));

        assertThat(result.citations())
                .extracting(citation -> citation.chunkId())
                .containsExactly(101L);
        assertThat(result.knowledgeBaseUsages())
                .extracting(
                        usage -> usage.knowledgeBaseId(),
                        usage -> usage.retrievedCount(),
                        usage -> usage.hitCount(),
                        usage -> usage.citationCount())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(11L, 1, 1, 1),
                        org.assertj.core.groups.Tuple.tuple(12L, 0, 0, 0));
    }

    /**
     * 验证语义过滤会先解析允许的索引记录，再交给向量存储检索。
     */
    @Test
    void pushesSemanticDocumentFilterIntoVectorSearch() {
        List<Double> queryVector = Collections.nCopies(1024, 0.1);
        when(repository.findActiveIndexes(List.of(11L)))
                .thenReturn(List.of(new ActiveIndex(11L, 3L, 8L)));
        when(modelInvoker.embed(8L, List.of("发薪日")))
                .thenReturn(List.of(queryVector));
        when(repository.findFilterRecordIds(
                        11L, 3L, List.of(1101L), List.of()))
                .thenReturn(List.of(91L));
        when(vectorStore.search(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(new VectorSearchHit(91L, 0.1, 0.9)));
        when(repository.mapSemanticCandidates(List.of(91L)))
                .thenReturn(List.of(new IndexReference(91L, 101L)));
        when(repository.findChunkDetails(List.of(101L)))
                .thenReturn(List.of(new ChunkDetail(
                        101L, 1101L, 11L, "薪资政策.md", "发薪",
                        "每月 10 日发薪。", 0, 8, 3L, null)));

        var result = service.search(new SearchRequest(
                List.of(11L),
                "发薪日",
                "SEMANTIC",
                null,
                null,
                3000,
                List.of(),
                1,
                "SCORE",
                Map.of(11L, new KnowledgeBasePolicy(
                        1.0,
                        0,
                        new KnowledgeFilter(List.of(1101L), List.of())))));

        ArgumentCaptor<com.haozgpt.vector.core.model.VectorSearchRequest> requestCaptor =
                ArgumentCaptor.forClass(
                        com.haozgpt.vector.core.model.VectorSearchRequest.class);
        verify(vectorStore).search(requestCaptor.capture());
        assertThat(requestCaptor.getValue().allowedRecordIds()).containsExactly(91L);
        assertThat(result.citations())
                .extracting(citation -> citation.chunkId())
                .containsExactly(101L);
    }

    /**
     * 验证 SCORE 策略保持旧分数排序，不使用权重和优先级改变顺序。
     */
    @Test
    void preservesScoreOrderingForCompatibleStrategy() {
        when(repository.findActiveIndexes(List.of(11L, 12L)))
                .thenReturn(List.of(
                        new ActiveIndex(11L, 3L, 8L),
                        new ActiveIndex(12L, 4L, 8L)));
        when(repository.searchKeyword(
                        List.of(11L), "发薪日", 30, List.of(), List.of()))
                .thenReturn(List.of(new ChunkCandidate(101L, 0.6)));
        when(repository.searchKeyword(
                        List.of(12L), "发薪日", 30, List.of(), List.of()))
                .thenReturn(List.of(new ChunkCandidate(201L, 0.9)));
        when(repository.findChunkDetails(List.of(101L, 201L)))
                .thenReturn(List.of(
                        new ChunkDetail(
                                101L, 1101L, 11L, "薪资政策.md", "发薪",
                                "每月 10 日发薪。", 0, 8, 3L, null),
                        new ChunkDetail(
                                201L, 1201L, 12L, "员工手册.md", "薪资",
                                "工资按月发放。", 0, 7, 4L, null)));

        var result = service.search(new SearchRequest(
                List.of(11L, 12L),
                "发薪日",
                "KEYWORD",
                null,
                null,
                3000,
                List.of(),
                null,
                "SCORE",
                Map.of(
                        11L,
                        new KnowledgeBasePolicy(
                                100.0,
                                100,
                                KnowledgeFilter.empty()))));

        assertThat(result.citations())
                .extracting(citation -> citation.chunkId())
                .containsExactly(201L, 101L);
    }

    /**
     * 验证 Rerank 最低相关度在重排后生效并写入最终评分事实。
     */
    @Test
    void appliesMinimumRelevanceAfterRerank() {
        when(repository.findActiveIndexes(List.of(11L)))
                .thenReturn(List.of(new ActiveIndex(11L, 3L, 8L)));
        when(repository.searchKeyword(
                        List.of(11L), "发薪日", 30, List.of(), List.of()))
                .thenReturn(List.of(
                        new ChunkCandidate(101L, 0.9),
                        new ChunkCandidate(102L, 0.8)));
        when(repository.findChunkDetails(List.of(101L, 102L)))
                .thenReturn(List.of(
                        new ChunkDetail(
                                101L, 1101L, 11L, "薪资政策.md", "概览",
                                "薪资按月发放。", 0, 6, 3L, null),
                        new ChunkDetail(
                                102L, 1101L, 11L, "薪资政策.md", "发薪",
                                "每月 10 日发薪。", 1, 8, 3L, null)));
        when(modelInvoker.rerank(
                        9L,
                        "发薪日",
                        List.of("薪资按月发放。", "每月 10 日发薪。")))
                .thenReturn(List.of(
                        new RerankItem(1, 0.95),
                        new RerankItem(0, 0.2)));

        var result = service.search(new SearchRequest(
                List.of(11L),
                "发薪日",
                "KEYWORD",
                9L,
                0.5,
                3000));

        assertThat(result.citations())
                .singleElement()
                .satisfies(citation -> {
                    assertThat(citation.chunkId()).isEqualTo(102L);
                    assertThat(citation.finalScoreType()).isEqualTo("RERANK");
                    assertThat(citation.rerankScore()).isEqualTo(0.95);
                });
        assertThat(result.knowledgeBaseUsages())
                .singleElement()
                .satisfies(usage -> {
                    assertThat(usage.retrievedCount()).isEqualTo(2);
                    assertThat(usage.hitCount()).isEqualTo(1);
                    assertThat(usage.citationCount()).isEqualTo(1);
                    assertThat(usage.maximumScore()).isEqualTo(0.95);
                    assertThat(usage.scoreType()).isEqualTo("RERANK");
                });
    }

    /**
     * 验证多知识库活动索引使用不同 Embedding 模型时拒绝运行。
     */
    @Test
    void rejectsKnowledgeBasesWithDifferentEmbeddingModels() {
        when(repository.findActiveIndexes(List.of(11L, 12L)))
                .thenReturn(List.of(
                        new ActiveIndex(11L, 3L, 8L),
                        new ActiveIndex(12L, 4L, 9L)));

        assertThatThrownBy(() -> service.search(new SearchRequest(
                List.of(11L, 12L),
                "发薪日",
                "KEYWORD",
                null,
                null,
                3000)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("相同 Embedding 模型");
    }
}
