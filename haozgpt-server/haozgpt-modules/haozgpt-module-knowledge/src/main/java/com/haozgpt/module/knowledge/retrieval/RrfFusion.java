package com.haozgpt.module.knowledge.retrieval;

import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RrfFusion {

    private static final int RANK_CONSTANT = 60;

    /**
     * 使用固定 RRF 公式融合语义与关键词候选。
     *
     * @param semanticCandidates 语义候选，顺序即名次
     * @param keywordCandidates 关键词候选，顺序即名次
     * @return 按融合分数稳定排序的候选
     */
    public List<FusedCandidate> fuse(
            List<RankedCandidate> semanticCandidates,
            List<RankedCandidate> keywordCandidates) {
        Map<Long, MutableCandidate> candidates = new LinkedHashMap<>();
        addRanking(candidates, semanticCandidates, true);
        addRanking(candidates, keywordCandidates, false);
        return candidates.values().stream()
                .map(MutableCandidate::toResult)
                .sorted(Comparator.comparingDouble(FusedCandidate::rrfScore)
                        .reversed()
                        .thenComparingInt(FusedCandidate::bestRank)
                        .thenComparingLong(FusedCandidate::chunkId))
                .toList();
    }

    /**
     * 将一条召回路线的名次和原始分数合并到分片。
     *
     * @param target 待合并候选
     * @param ranking 当前路线候选
     * @param semantic 是否为语义路线
     */
    private void addRanking(
            Map<Long, MutableCandidate> target,
            List<RankedCandidate> ranking,
            boolean semantic) {
        if (ranking == null) {
            return;
        }
        Set<Long> seenChunkIds = new HashSet<>();
        for (int index = 0; index < ranking.size(); index++) {
            RankedCandidate candidate = ranking.get(index);
            if (candidate == null || seenChunkIds.contains(candidate.chunkId())) {
                continue;
            }
            seenChunkIds.add(candidate.chunkId());
            int rank = index + 1;
            MutableCandidate merged =
                    target.computeIfAbsent(candidate.chunkId(), MutableCandidate::new);
            merged.add(rank, candidate.score(), semantic);
        }
    }

    public record RankedCandidate(long chunkId, double score) {
    }

    public record FusedCandidate(
            long chunkId,
            Double semanticScore,
            Double keywordScore,
            double rrfScore,
            int bestRank) {
    }

    private static final class MutableCandidate {

        private final long chunkId;
        private Double semanticScore;
        private Double keywordScore;
        private double rrfScore;
        private int bestRank = Integer.MAX_VALUE;

        /**
         * 创建一个待融合分片。
         *
         * @param chunkId 分片主键
         */
        private MutableCandidate(long chunkId) {
            this.chunkId = chunkId;
        }

        /**
         * 累加一条召回路线的名次分数。
         *
         * @param rank 当前路线名次
         * @param score 当前路线原始分数
         * @param semantic 是否为语义路线
         */
        private void add(int rank, double score, boolean semantic) {
            rrfScore += 1.0 / (RANK_CONSTANT + rank);
            bestRank = Math.min(bestRank, rank);
            if (semantic) {
                semanticScore = score;
            } else {
                keywordScore = score;
            }
        }

        /**
         * 转换为不可变融合结果。
         *
         * @return 融合结果
         */
        private FusedCandidate toResult() {
            return new FusedCandidate(
                    chunkId,
                    semanticScore,
                    keywordScore,
                    rrfScore,
                    bestRank);
        }
    }
}
