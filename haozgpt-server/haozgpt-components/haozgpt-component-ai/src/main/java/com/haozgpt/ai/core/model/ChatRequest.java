package com.haozgpt.ai.core.model;

import java.util.List;

public record ChatRequest(List<ChatMessage> messages) {

    /**
     * 复制消息列表，避免调用期间被外部修改。
     */
    public ChatRequest {
        messages = List.copyOf(messages);
        if (messages.isEmpty()) {
            throw new IllegalArgumentException("消息列表不能为空");
        }
    }
}
