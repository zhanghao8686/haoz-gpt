package com.haozgpt.ai.core.model;

import java.util.List;

public record EmbeddingItem(int index, List<Double> vector) {

    /**
     * 复制向量数据，避免结果被外部修改。
     */
    public EmbeddingItem {
        vector = List.copyOf(vector);
        if (index < 0 || vector.isEmpty()) {
            throw new IllegalArgumentException("Embedding 结果无效");
        }
    }
}
