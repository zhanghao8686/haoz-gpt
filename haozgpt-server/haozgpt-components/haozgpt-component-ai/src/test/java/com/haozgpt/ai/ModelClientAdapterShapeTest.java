package com.haozgpt.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.ai.core.model.ModelCapability;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.ai.core.port.ChatModelClient;
import com.haozgpt.ai.core.port.EmbeddingModelClient;
import com.haozgpt.ai.core.port.ModelClient;
import com.haozgpt.ai.core.port.RerankModelClient;
import java.lang.reflect.InvocationTargetException;
import java.net.http.HttpClient;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ModelClientAdapterShapeTest {

    /**
     * 验证两个真实适配器实现三种稳定端口并声明供应商能力。
     */
    @Test
    void adaptersDeclareProviderAndCapabilities() {
        assertAdapter(
                "com.haozgpt.ai.adapter.openai.OpenAiCompatibleModelClient",
                ProviderType.OPENAI_COMPATIBLE);
        assertAdapter(
                "com.haozgpt.ai.adapter.bailian.BailianModelClient",
                ProviderType.BAILIAN);
    }

    /**
     * 校验适配器的端口类型、供应商和能力集合。
     *
     * @param className 适配器完整类名
     * @param providerType 预期供应商类型
     */
    private void assertAdapter(String className, ProviderType providerType) {
        ModelClient client = newClient(className);

        assertThat(client.getClass().getDeclaredMethods())
                .extracting(method -> method.getName())
                .contains("providerType", "supportedCapabilities");
        assertThat(client)
                .isInstanceOf(ChatModelClient.class)
                .isInstanceOf(EmbeddingModelClient.class)
                .isInstanceOf(RerankModelClient.class);
        assertThat(client.providerType()).isEqualTo(providerType);
        assertThat(client.supportedCapabilities())
                .containsExactlyInAnyOrderElementsOf(Set.of(
                        ModelCapability.CHAT,
                        ModelCapability.EMBEDDING,
                        ModelCapability.RERANK));
    }

    /**
     * 使用适配器公共构造方法创建测试实例。
     *
     * @param className 适配器完整类名
     * @return 模型客户端实例
     */
    private ModelClient newClient(String className) {
        try {
            Class<?> type = Class.forName(className);
            return (ModelClient) type
                    .getConstructor(HttpClient.class, ObjectMapper.class)
                    .newInstance(HttpClient.newHttpClient(), new ObjectMapper());
        } catch (ClassNotFoundException exception) {
            throw new AssertionError("缺少模型适配器 " + className, exception);
        } catch (NoSuchMethodException
                | InstantiationException
                | IllegalAccessException
                | InvocationTargetException exception) {
            throw new AssertionError("模型适配器无法创建 " + className, exception);
        }
    }
}
