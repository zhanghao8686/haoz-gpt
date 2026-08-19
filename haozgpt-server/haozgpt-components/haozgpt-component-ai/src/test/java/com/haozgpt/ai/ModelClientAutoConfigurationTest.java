package com.haozgpt.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.ai.adapter.bailian.BailianModelClient;
import com.haozgpt.ai.adapter.openai.OpenAiCompatibleModelClient;
import com.haozgpt.ai.core.ModelClientRegistry;
import com.haozgpt.ai.core.model.ProviderType;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ModelClientAutoConfigurationTest {

    private static final String AUTO_CONFIGURATION_IMPORTS =
            "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports";
    private static final String AUTO_CONFIGURATION_CLASS =
            "com.haozgpt.ai.config.HaozGptAiAutoConfiguration";

    /**
     * 验证 AI 组件声明了 Spring Boot 自动配置入口。
     */
    @Test
    void registersSpringBootAutoConfiguration() throws IOException {
        boolean registered = Collections.list(
                        getClass().getClassLoader().getResources(AUTO_CONFIGURATION_IMPORTS))
                .stream()
                .anyMatch(resource -> {
                    try (var inputStream = resource.openStream()) {
                        return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8)
                                .contains(AUTO_CONFIGURATION_CLASS);
                    } catch (IOException exception) {
                        throw new IllegalStateException("读取自动配置发现文件失败", exception);
                    }
                });

        assertThat(registered).isTrue();
    }

    /**
     * 验证自动配置可以实际启动并暴露唯一模型客户端注册表。
     */
    @Test
    void createsUsableModelClientRegistry() {
        Class<?> autoConfiguration = loadAutoConfiguration();

        assertThat(autoConfiguration).hasAnnotation(AutoConfiguration.class);
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(autoConfiguration))
                .run(context -> {
                    assertThat(context).hasSingleBean(ModelClientRegistry.class);
                    ModelClientRegistry registry = context.getBean(ModelClientRegistry.class);
                    assertThat(registry.chat(ProviderType.OPENAI_COMPATIBLE))
                            .isInstanceOf(OpenAiCompatibleModelClient.class);
                    assertThat(registry.embedding(ProviderType.BAILIAN))
                            .isInstanceOf(BailianModelClient.class);
                    assertThat(registry.rerank(ProviderType.BAILIAN))
                            .isInstanceOf(BailianModelClient.class);
                    assertThat(context.getBean(
                                    "haozGptModelHttpClient",
                                    HttpClient.class)
                                    .connectTimeout())
                            .contains(Duration.ofSeconds(10));
                });
    }

    /**
     * 验证对话、Embedding 和 Rerank 使用约定的读取超时。
     */
    @Test
    void usesRequiredReadTimeouts() throws ReflectiveOperationException {
        assertThat(duration(OpenAiCompatibleModelClient.class, "CHAT_TIMEOUT"))
                .isEqualTo(Duration.ofSeconds(120));
        assertThat(duration(OpenAiCompatibleModelClient.class, "MODEL_TIMEOUT"))
                .isEqualTo(Duration.ofSeconds(60));
        assertThat(duration(BailianModelClient.class, "RERANK_TIMEOUT"))
                .isEqualTo(Duration.ofSeconds(60));
    }

    /**
     * 加载 imports 文件声明的自动配置类型。
     *
     * @return 自动配置类型
     */
    private Class<?> loadAutoConfiguration() {
        try {
            return Class.forName(AUTO_CONFIGURATION_CLASS);
        } catch (ClassNotFoundException exception) {
            throw new AssertionError("自动配置发现文件指向了不存在的类", exception);
        }
    }

    /**
     * 读取适配器声明的固定超时。
     *
     * @param type 适配器类型
     * @param fieldName 超时字段名
     * @return 固定超时
     */
    private Duration duration(Class<?> type, String fieldName)
            throws ReflectiveOperationException {
        Field field = type.getDeclaredField(fieldName);
        field.setAccessible(true);
        return (Duration) field.get(null);
    }
}
