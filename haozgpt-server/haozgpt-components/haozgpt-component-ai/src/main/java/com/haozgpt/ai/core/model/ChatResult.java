package com.haozgpt.ai.core.model;

import java.util.Objects;

public record ChatResult(String content) {

    /**
     * 校验模型返回的文本内容。
     */
    public ChatResult {
        Objects.requireNonNull(content, "对话结果不能为空");
    }
}
