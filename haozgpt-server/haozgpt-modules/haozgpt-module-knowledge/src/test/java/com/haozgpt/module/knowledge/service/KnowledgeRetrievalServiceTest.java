package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
import org.junit.jupiter.api.Test;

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
        when(repository.searchKeyword(List.of(7L), "错误码 E1001", 30))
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
        when(repository.searchKeyword(List.of(7L), "它怎么配置？", 30))
                .thenReturn(List.of(new ChunkCandidate(11L, 0.9)));
        when(repository.searchKeyword(List.of(7L), "HaozGPT 如何配置 MinIO？", 30))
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
        verify(repository).searchKeyword(List.of(7L), "它怎么配置？", 30);
        verify(repository).searchKeyword(List.of(7L), "HaozGPT 如何配置 MinIO？", 30);
    }
}
