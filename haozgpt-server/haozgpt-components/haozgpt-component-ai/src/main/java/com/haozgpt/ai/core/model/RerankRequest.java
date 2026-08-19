package com.haozgpt.ai.core.model;

import java.util.List;

public record RerankRequest(String query, List<String> documents, int topN) {

    /**
     * 校验查询、候选文档和返回数量。
     */
    public RerankRequest {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Rerank 查询不能为空");
        }
        documents = List.copyOf(documents);
        if (documents.isEmpty() || topN <= 0 || topN > documents.size()) {
            throw new IllegalArgumentException("Rerank 候选或返回数量无效");
        }
    }
}
