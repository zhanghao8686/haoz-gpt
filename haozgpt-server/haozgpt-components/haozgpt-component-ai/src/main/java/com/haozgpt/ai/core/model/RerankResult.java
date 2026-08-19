package com.haozgpt.ai.core.model;

import java.util.List;

public record RerankResult(List<RerankItem> items) {

    /**
     * 复制重排结果列表。
     */
    public RerankResult {
        items = List.copyOf(items);
    }
}
