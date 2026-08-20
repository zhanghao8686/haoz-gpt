package com.haozgpt.ai.core.model;

import java.util.Objects;

public record ChatResult(
        String content,
        String model,
        String finishReason,
        Long promptTokens,
        Long completionTokens,
        String providerRequestId,
        Long firstTokenLatencyMs,
        Long totalLatencyMs) {

    /**
     * 校验模型返回内容和可选的真实计量数据。
     */
    public ChatResult {
        Objects.requireNonNull(content, "对话结果不能为空");
        validateNonNegative(promptTokens, "输入 Token");
        validateNonNegative(completionTokens, "输出 Token");
        validateNonNegative(firstTokenLatencyMs, "首字耗时");
        validateNonNegative(totalLatencyMs, "总耗时");
    }

    /**
     * 创建只有正文的兼容对话结果。
     *
     * @param content 模型正文
     */
    public ChatResult(String content) {
        this(content, null, null, null, null, null, null, null);
    }

    /**
     * 校验供应商返回的可选非负数值。
     *
     * @param value 待校验值
     * @param name 字段名称
     */
    private static void validateNonNegative(Long value, String name) {
        if (value != null && value < 0) {
            throw new IllegalArgumentException(name + "不能为负数");
        }
    }
}
