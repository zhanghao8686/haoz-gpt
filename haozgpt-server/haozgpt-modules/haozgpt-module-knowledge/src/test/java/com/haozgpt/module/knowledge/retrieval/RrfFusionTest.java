package com.haozgpt.module.knowledge.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class RrfFusionTest {

    private final RrfFusion fusion = new RrfFusion();

    /**
     * 验证混合召回按固定 k 值融合，并以最佳单路名次和分片主键稳定处理同分。
     */
    @Test
    void fusesRankingsDeterministically() {
        List<RrfFusion.RankedCandidate> semantic = List.of(
                new RrfFusion.RankedCandidate(20L, 0.91),
                new RrfFusion.RankedCandidate(10L, 0.82));
        List<RrfFusion.RankedCandidate> keyword = List.of(
                new RrfFusion.RankedCandidate(10L, 0.73),
                new RrfFusion.RankedCandidate(30L, 0.69));

        List<RrfFusion.FusedCandidate> result = fusion.fuse(semantic, keyword);

        assertThat(result).extracting(RrfFusion.FusedCandidate::chunkId)
                .containsExactly(10L, 20L, 30L);
        assertThat(result.getFirst().semanticScore()).isEqualTo(0.82);
        assertThat(result.getFirst().keywordScore()).isEqualTo(0.73);
        assertThat(result.getFirst().rrfScore())
                .isEqualTo((1.0 / 62) + (1.0 / 61));
        assertThat(result.get(1).rrfScore()).isEqualTo(1.0 / 61);
        assertThat(result.get(2).rrfScore()).isEqualTo(1.0 / 62);
    }
}
