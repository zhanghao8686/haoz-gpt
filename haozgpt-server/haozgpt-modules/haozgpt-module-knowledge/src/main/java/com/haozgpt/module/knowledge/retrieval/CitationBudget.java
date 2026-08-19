package com.haozgpt.module.knowledge.retrieval;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class CitationBudget {

    /**
     * 按排序选择完整分片，下一片超出预算时停止。
     *
     * @param candidates 已完成最终排序的候选
     * @param tokenBudget 引用 Token 预算
     * @return 未超过预算且按分片去重的引用
     */
    public List<CitationCandidate> select(
            List<CitationCandidate> candidates,
            int tokenBudget) {
        if (candidates == null || tokenBudget <= 0) {
            return List.of();
        }
        List<CitationCandidate> selected = new ArrayList<>();
        Set<Long> selectedChunkIds = new HashSet<>();
        int usedTokens = 0;
        for (CitationCandidate candidate : candidates) {
            if (candidate == null || !selectedChunkIds.add(candidate.chunkId())) {
                continue;
            }
            if (usedTokens + candidate.tokenCount() > tokenBudget) {
                break;
            }
            selected.add(candidate);
            usedTokens += candidate.tokenCount();
        }
        return List.copyOf(selected);
    }

    public record CitationCandidate(long chunkId, int tokenCount) {

        /**
         * 校验引用候选包含有效分片和 Token 数。
         */
        public CitationCandidate {
            if (chunkId <= 0 || tokenCount <= 0) {
                throw new IllegalArgumentException("引用候选无效");
            }
        }
    }
}
