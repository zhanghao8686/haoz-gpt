package com.haozgpt.module.knowledge.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CitationBudgetTest {

    private final CitationBudget citationBudget = new CitationBudget();

    /**
     * 验证引用只选择完整分片，遇到下一个分片超出预算时立即停止。
     */
    @Test
    void stopsBeforeExceedingWholeChunkBudget() {
        List<CitationBudget.CitationCandidate> candidates = List.of(
                new CitationBudget.CitationCandidate(1L, 1_200),
                new CitationBudget.CitationCandidate(2L, 1_400),
                new CitationBudget.CitationCandidate(3L, 500));

        List<CitationBudget.CitationCandidate> result =
                citationBudget.select(candidates, 3_000);

        assertThat(result).extracting(CitationBudget.CitationCandidate::chunkId)
                .containsExactly(1L, 2L);
        assertThat(result.stream()
                        .mapToInt(CitationBudget.CitationCandidate::tokenCount)
                        .sum())
                .isEqualTo(2_600);
    }

    /**
     * 验证重复分片不会重复占用引用预算。
     */
    @Test
    void countsEachChunkOnlyOnce() {
        List<CitationBudget.CitationCandidate> candidates = List.of(
                new CitationBudget.CitationCandidate(1L, 1_000),
                new CitationBudget.CitationCandidate(1L, 1_000),
                new CitationBudget.CitationCandidate(2L, 1_500));

        assertThat(citationBudget.select(candidates, 3_000))
                .extracting(CitationBudget.CitationCandidate::chunkId)
                .containsExactly(1L, 2L);
    }
}
