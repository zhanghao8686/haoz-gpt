package com.haozgpt.ai.core;

import com.haozgpt.ai.core.exception.ModelClientErrorCode;
import com.haozgpt.ai.core.exception.ModelClientException;
import com.haozgpt.ai.core.model.ModelCapability;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.ai.core.port.ChatModelClient;
import com.haozgpt.ai.core.port.EmbeddingModelClient;
import com.haozgpt.ai.core.port.ModelClient;
import com.haozgpt.ai.core.port.RerankModelClient;
import java.util.List;

public final class ModelClientRegistry {

    private final List<ModelClient> clients;

    /**
     * 使用已装配的模型客户端创建注册表。
     *
     * @param clients 可用模型客户端
     */
    public ModelClientRegistry(List<ModelClient> clients) {
        this.clients = List.copyOf(clients);
    }

    /**
     * 按供应商和能力获取模型客户端。
     *
     * @param providerType 供应商类型
     * @param capability 模型能力
     * @return 匹配的模型客户端
     */
    public ModelClient get(ProviderType providerType, ModelCapability capability) {
        return clients.stream()
                .filter(client -> client.providerType() == providerType)
                .filter(client -> client.supportedCapabilities().contains(capability))
                .findFirst()
                .orElseThrow(() -> new ModelClientException(
                        ModelClientErrorCode.CAPABILITY_UNSUPPORTED));
    }

    /**
     * 获取指定供应商的对话客户端。
     *
     * @param providerType 供应商类型
     * @return 对话客户端
     */
    public ChatModelClient chat(ProviderType providerType) {
        return ChatModelClient.class.cast(get(providerType, ModelCapability.CHAT));
    }

    /**
     * 获取指定供应商的 Embedding 客户端。
     *
     * @param providerType 供应商类型
     * @return Embedding 客户端
     */
    public EmbeddingModelClient embedding(ProviderType providerType) {
        return EmbeddingModelClient.class.cast(get(providerType, ModelCapability.EMBEDDING));
    }

    /**
     * 获取指定供应商的 Rerank 客户端。
     *
     * @param providerType 供应商类型
     * @return Rerank 客户端
     */
    public RerankModelClient rerank(ProviderType providerType) {
        return RerankModelClient.class.cast(get(providerType, ModelCapability.RERANK));
    }
}
