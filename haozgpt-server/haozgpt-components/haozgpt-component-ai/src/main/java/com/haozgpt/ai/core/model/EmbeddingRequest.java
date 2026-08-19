package com.haozgpt.ai.core.model;

import java.util.List;

public record EmbeddingRequest(List<String> inputs) {

    /**
     * 复制输入列表并拒绝空请求。
     */
    public EmbeddingRequest {
        inputs = List.copyOf(inputs);
        if (inputs.isEmpty()) {
            throw new IllegalArgumentException("Embedding 输入不能为空");
        }
    }
}
