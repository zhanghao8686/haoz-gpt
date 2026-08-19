package com.haozgpt.ai.core.model;

public record RerankItem(int index, double score) {

    /**
     * 校验重排结果索引。
     */
    public RerankItem {
        if (index < 0 || !Double.isFinite(score)) {
            throw new IllegalArgumentException("Rerank 结果无效");
        }
    }
}
