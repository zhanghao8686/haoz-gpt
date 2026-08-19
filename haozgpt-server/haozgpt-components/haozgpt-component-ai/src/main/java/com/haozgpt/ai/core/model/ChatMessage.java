package com.haozgpt.ai.core.model;

import java.util.Objects;

public record ChatMessage(String role, String content) {

    /**
     * 校验消息角色和内容。
     */
    public ChatMessage {
        if (role == null || role.isBlank()) {
            throw new IllegalArgumentException("消息角色不能为空");
        }
        Objects.requireNonNull(content, "消息内容不能为空");
    }
}
