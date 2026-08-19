package com.haozgpt.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.storage.adapter.minio.MinioObjectStorage;
import com.haozgpt.storage.config.HaozGptStorageAutoConfiguration;
import com.haozgpt.storage.config.HaozGptStorageProperties;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.port.ObjectStorage;
import io.minio.MinioClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ObjectStorageAutoConfigurationTest {

    private static final String AUTO_CONFIGURATION_IMPORTS =
            "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports";
    private static final String AUTO_CONFIGURATION_CLASS =
            "com.haozgpt.storage.config.HaozGptStorageAutoConfiguration";

    /**
     * 验证 Storage 组件声明了 Spring Boot 自动配置入口。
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
     * 验证 MINIO 属性可以绑定并装配对象存储端口。
     */
    @Test
    void configuresMinioObjectStorageFromProperties() {
        contextRunner()
                .withPropertyValues(
                        "haozgpt.storage.type=MINIO",
                        "haozgpt.storage.endpoint=http://127.0.0.1:9000",
                        "haozgpt.storage.access-key=test-access",
                        "haozgpt.storage.secret-key=test-secret",
                        "haozgpt.storage.bucket=knowledge")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(MinioClient.class);
                    assertThat(context).hasSingleBean(ObjectStorage.class);
                    assertThat(context.getBean(ObjectStorage.class))
                            .isInstanceOf(MinioObjectStorage.class);
                    HaozGptStorageProperties properties =
                            context.getBean(HaozGptStorageProperties.class);
                    assertThat(properties.type()).isEqualTo(StorageType.MINIO);
                    assertThat(properties.bucket()).isEqualTo("knowledge");
                });
    }

    /**
     * 验证缺失必要 MinIO 配置时应用启动失败，且错误不包含已提供的密钥。
     */
    @Test
    void rejectsIncompleteMinioConfigurationWithoutLeakingSecret() {
        String secretKey = "secret-must-not-leak";

        contextRunner()
                .withPropertyValues(
                        "haozgpt.storage.type=MINIO",
                        "haozgpt.storage.endpoint=http://127.0.0.1:9000",
                        "haozgpt.storage.secret-key=" + secretKey,
                        "haozgpt.storage.bucket=knowledge")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasMessageContaining("对象存储 Access Key 不能为空");
                    assertThat(context.getStartupFailure().toString())
                            .doesNotContain(secretKey);
                });
    }

    /**
     * 创建只加载 Storage 自动配置的测试上下文。
     *
     * @return 应用上下文运行器
     */
    private ApplicationContextRunner contextRunner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HaozGptStorageAutoConfiguration.class));
    }
}
