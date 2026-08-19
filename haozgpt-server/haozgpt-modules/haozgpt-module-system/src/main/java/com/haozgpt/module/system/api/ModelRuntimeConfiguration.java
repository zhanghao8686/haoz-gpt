package com.haozgpt.module.system.api;

import java.util.Map;

public record ModelRuntimeConfiguration(
        long modelConfigId,
        String providerType,
        String capability,
        String baseUrl,
        String apiKey,
        String modelName,
        Integer embeddingDimension,
        String endpointOverride,
        Map<String, Object> extensionConfig) {
}
