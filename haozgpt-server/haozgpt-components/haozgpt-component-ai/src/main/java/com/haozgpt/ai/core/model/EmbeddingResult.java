package com.haozgpt.ai.core.model;

import java.util.List;

public record EmbeddingResult(List<EmbeddingItem> items) {

    /**
     * 复制 Embedding 结果列表。
     */
    public EmbeddingResult {
        items = List.copyOf(items);
    }
}
