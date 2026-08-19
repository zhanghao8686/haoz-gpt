package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.haozgpt.ai.core.ModelClientRegistry;
import com.haozgpt.ai.core.model.EmbeddingItem;
import com.haozgpt.ai.core.model.EmbeddingResult;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.ai.core.port.EmbeddingModelClient;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.vector.core.port.VectorStore;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KnowledgeModelInvokerTest {

    private final ModelRuntimeConfigurationService configurationService =
            mock(ModelRuntimeConfigurationService.class);
    private final ModelClientRegistry registry = mock(ModelClientRegistry.class);
    private final EmbeddingModelClient embeddingClient = mock(EmbeddingModelClient.class);
    private final VectorStore vectorStore = mock(VectorStore.class);
    private final KnowledgeModelInvoker invoker =
            new KnowledgeModelInvoker(configurationService, registry, vectorStore);

    /**
     * 验证模型返回乱序时仍按请求输入顺序恢复向量。
     */
    @Test
    void restoresEmbeddingInputOrder() {
        when(vectorStore.dimension()).thenReturn(1024);
        when(configurationService.resolve(7L)).thenReturn(embeddingConfiguration());
        when(registry.embedding(ProviderType.OPENAI_COMPATIBLE)).thenReturn(embeddingClient);
        List<Double> first = vector(0.1);
        List<Double> second = vector(0.2);
        when(embeddingClient.embed(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new EmbeddingResult(List.of(
                        new EmbeddingItem(1, second),
                        new EmbeddingItem(0, first))));

        assertThat(invoker.embed(7L, List.of("first", "second")))
                .containsExactly(first, second);
    }

    /**
     * 验证缺失结果或维度错误会拒绝索引，不能把错误向量写入存储。
     */
    @Test
    void rejectsInvalidEmbeddingResponse() {
        when(vectorStore.dimension()).thenReturn(1024);
        when(configurationService.resolve(7L)).thenReturn(embeddingConfiguration());
        when(registry.embedding(ProviderType.OPENAI_COMPATIBLE)).thenReturn(embeddingClient);
        when(embeddingClient.embed(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new EmbeddingResult(List.of(
                        new EmbeddingItem(0, List.of(0.1, 0.2)))));

        assertThatThrownBy(() -> invoker.embed(7L, List.of("first")))
                .hasMessageContaining("Embedding");
    }

    /**
     * 创建固定 1024 维测试向量。
     *
     * @param value 每一维的值
     * @return 测试向量
     */
    private List<Double> vector(double value) {
        return Collections.nCopies(1024, value);
    }

    /**
     * 创建可用于知识索引的模型运行配置。
     *
     * @return Embedding 模型运行配置
     */
    private ModelRuntimeConfiguration embeddingConfiguration() {
        return new ModelRuntimeConfiguration(
                7L,
                "OPENAI_COMPATIBLE",
                "EMBEDDING",
                "http://localhost",
                "test-key",
                "embedding-model",
                1024,
                null,
                Map.of());
    }
}
