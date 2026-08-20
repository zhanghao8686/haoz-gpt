package com.haozgpt.module.knowledge.service;

import com.haozgpt.ai.core.ModelClientRegistry;
import com.haozgpt.ai.core.model.ChatMessage;
import com.haozgpt.ai.core.model.ChatRequest;
import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.ai.core.model.EmbeddingItem;
import com.haozgpt.ai.core.model.EmbeddingRequest;
import com.haozgpt.ai.core.model.ModelCapability;
import com.haozgpt.ai.core.model.ModelClientConfig;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.ai.core.model.RerankItem;
import com.haozgpt.ai.core.model.RerankRequest;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.vector.core.port.VectorStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeModelInvoker {

    private final ModelRuntimeConfigurationService configurationService;
    private final ModelClientRegistry modelClientRegistry;
    private final VectorStore vectorStore;

    /**
     * 创建知识检索模型调用器。
     *
     * @param configurationService 模型运行配置服务
     * @param modelClientRegistry 模型客户端注册表
     * @param vectorStore 向量存储端口
     */
    public KnowledgeModelInvoker(
            ModelRuntimeConfigurationService configurationService,
            ModelClientRegistry modelClientRegistry,
            VectorStore vectorStore) {
        this.configurationService = configurationService;
        this.modelClientRegistry = modelClientRegistry;
        this.vectorStore = vectorStore;
    }

    /**
     * 调用 Embedding 模型并按原输入顺序恢复固定维度向量。
     *
     * @param modelConfigId Embedding 模型配置主键
     * @param inputs 待向量化文本
     * @return 与输入顺序一致的向量
     */
    public List<List<Double>> embed(long modelConfigId, List<String> inputs) {
        ModelRuntimeConfiguration runtime = requireCapability(modelConfigId, "EMBEDDING");
        int vectorDimension = vectorStore.dimension();
        if (runtime.embeddingDimension() == null
                || runtime.embeddingDimension() != vectorDimension) {
            throw invalidEmbedding();
        }
        var result = modelClientRegistry
                .embedding(ProviderType.valueOf(runtime.providerType()))
                .embed(toClientConfig(runtime), new EmbeddingRequest(inputs));
        if (result.items().size() != inputs.size()) {
            throw invalidEmbedding();
        }
        List<List<Double>> ordered = new ArrayList<>(java.util.Collections.nCopies(
                inputs.size(), null));
        Set<Integer> seenIndexes = new HashSet<>();
        for (EmbeddingItem item : result.items()) {
            if (item.index() >= inputs.size()
                    || !seenIndexes.add(item.index())
                    || item.vector().size() != vectorDimension) {
                throw invalidEmbedding();
            }
            ordered.set(item.index(), item.vector());
        }
        if (ordered.stream().anyMatch(java.util.Objects::isNull)) {
            throw invalidEmbedding();
        }
        return List.copyOf(ordered);
    }

    /**
     * 使用可选 Rerank 模型重排候选正文。
     *
     * @param modelConfigId Rerank 模型配置主键
     * @param query 原始用户问题
     * @param documents 候选正文
     * @return 模型返回的候选索引和分数
     */
    public List<RerankItem> rerank(
            long modelConfigId,
            String query,
            List<String> documents) {
        ModelRuntimeConfiguration runtime = requireCapability(modelConfigId, "RERANK");
        int topN = Math.min(20, documents.size());
        var result = modelClientRegistry
                .rerank(ProviderType.valueOf(runtime.providerType()))
                .rerank(
                        toClientConfig(runtime),
                        new RerankRequest(query, documents, topN));
        Set<Integer> seenIndexes = new HashSet<>();
        for (RerankItem item : result.items()) {
            if (item.index() >= documents.size() || !seenIndexes.add(item.index())) {
                throw new IllegalStateException("Rerank 模型返回无效结果");
            }
        }
        return result.items();
    }

    /**
     * 调用指定的对话模型。
     *
     * @param modelConfigId 对话模型配置主键
     * @param messages 对话消息
     * @return 模型对话结果
     */
    public ChatResult chat(long modelConfigId, List<ChatMessage> messages) {
        ModelRuntimeConfiguration runtime = requireCapability(modelConfigId, "CHAT");
        return modelClientRegistry
                .chat(ProviderType.valueOf(runtime.providerType()))
                .chat(toClientConfig(runtime), new ChatRequest(messages));
    }

    /**
     * 解析并校验指定模型能力。
     *
     * @param modelConfigId 模型配置主键
     * @param expectedCapability 期望能力
     * @return 模型运行配置
     */
    private ModelRuntimeConfiguration requireCapability(
            long modelConfigId,
            String expectedCapability) {
        ModelRuntimeConfiguration runtime = configurationService.resolve(modelConfigId);
        if (!expectedCapability.equals(runtime.capability())) {
            throw new IllegalArgumentException("知识检索模型能力不匹配");
        }
        return runtime;
    }

    /**
     * 转换为模型组件统一配置。
     *
     * @param runtime 运行配置
     * @return 模型客户端配置
     */
    private ModelClientConfig toClientConfig(ModelRuntimeConfiguration runtime) {
        return new ModelClientConfig(
                ProviderType.valueOf(runtime.providerType()),
                ModelCapability.valueOf(runtime.capability()),
                runtime.baseUrl(),
                runtime.apiKey(),
                runtime.modelName(),
                runtime.endpointOverride());
    }

    /**
     * 创建固定且脱敏的 Embedding 响应错误。
     *
     * @return Embedding 响应错误
     */
    private IllegalStateException invalidEmbedding() {
        return new IllegalStateException("Embedding 模型返回数量、顺序或维度无效");
    }
}
