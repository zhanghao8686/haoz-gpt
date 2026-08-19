package com.haozgpt.ai.core.model;

import java.util.Objects;

public record ModelClientConfig(
        ProviderType providerType,
        ModelCapability capability,
        String baseUrl,
        String apiKey,
        String model,
        String endpointOverride) {

    /**
     * 校验模型调用所需的基础配置，端点覆盖允许为空。
     */
    public ModelClientConfig {
        Objects.requireNonNull(providerType, "供应商类型不能为空");
        Objects.requireNonNull(capability, "模型能力不能为空");
        requireText(baseUrl, "模型服务地址不能为空");
        requireText(apiKey, "API Key 不能为空");
        requireText(model, "模型名称不能为空");
        endpointOverride = endpointOverride == null || endpointOverride.isBlank()
                ? null
                : endpointOverride.trim();
    }

    /**
     * 返回不包含 API Key 的配置摘要。
     *
     * @return 脱敏后的配置摘要
     */
    @Override
    public String toString() {
        return "ModelClientConfig[providerType=" + providerType
                + ", capability=" + capability
                + ", baseUrl=" + baseUrl
                + ", apiKey=***"
                + ", model=" + model
                + ", endpointOverride=" + endpointOverride
                + "]";
    }

    /**
     * 校验必填文本。
     *
     * @param value 待校验文本
     * @param message 校验失败提示
     */
    private static void requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }
}
