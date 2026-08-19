package com.haozgpt.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelClientPublicApiTest {

    /**
     * 验证供应商和模型能力只包含首版约定值。
     */
    @Test
    void exposesOnlySupportedProviderAndCapabilityValues() throws ClassNotFoundException {
        assertThat(enumNames("com.haozgpt.ai.core.model.ProviderType"))
                .containsExactly("OPENAI_COMPATIBLE", "BAILIAN");
        assertThat(enumNames("com.haozgpt.ai.core.model.ModelCapability"))
                .containsExactly("CHAT", "EMBEDDING", "RERANK");
    }

    /**
     * 验证端口、内部不可变 DTO、稳定异常和注册表均可供业务模块调用。
     */
    @Test
    void exposesStablePortsImmutableDtosAndRegistry() throws ClassNotFoundException {
        assertThat(load("com.haozgpt.ai.core.port.ChatModelClient").isInterface()).isTrue();
        assertThat(load("com.haozgpt.ai.core.port.EmbeddingModelClient").isInterface()).isTrue();
        assertThat(load("com.haozgpt.ai.core.port.RerankModelClient").isInterface()).isTrue();

        List.of(
                        "ModelClientConfig",
                        "ChatMessage",
                        "ChatRequest",
                        "ChatResult",
                        "EmbeddingRequest",
                        "EmbeddingItem",
                        "EmbeddingResult",
                        "RerankRequest",
                        "RerankItem",
                        "RerankResult")
                .forEach(typeName ->
                        assertThat(load("com.haozgpt.ai.core.model." + typeName).isRecord()).isTrue());

        assertThat(load("com.haozgpt.ai.core.ModelClientRegistry")).isNotNull();
        assertThat(load("com.haozgpt.ai.core.exception.ModelClientException")).isNotNull();
        assertThat(enumNames("com.haozgpt.ai.core.exception.ModelClientErrorCode"))
                .containsExactly(
                        "CAPABILITY_UNSUPPORTED",
                        "PROVIDER_UNAVAILABLE",
                        "HTTP_ERROR",
                        "TIMEOUT",
                        "INVALID_RESPONSE");
    }

    /**
     * 读取枚举常量名称。
     *
     * @param className 枚举完整类名
     * @return 按声明顺序排列的枚举常量名称
     */
    private List<String> enumNames(String className) throws ClassNotFoundException {
        return Arrays.stream(load(className).getEnumConstants())
                .map(Object::toString)
                .toList();
    }

    /**
     * 按完整类名加载公共类型。
     *
     * @param className 完整类名
     * @return 已加载类型
     */
    private Class<?> load(String className) {
        try {
            return Class.forName(className);
        } catch (ClassNotFoundException exception) {
            throw new AssertionError("缺少公共类型 " + className, exception);
        }
    }
}
