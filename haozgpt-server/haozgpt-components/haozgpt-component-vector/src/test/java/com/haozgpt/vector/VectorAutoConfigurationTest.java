package com.haozgpt.vector;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.vector.adapter.pgvector.PgVectorStore;
import com.haozgpt.vector.config.HaozGptVectorAutoConfiguration;
import com.haozgpt.vector.core.port.VectorStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class VectorAutoConfigurationTest {

    private static final String AUTO_CONFIGURATION_IMPORTS =
            "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports";

    /**
     * 验证组件通过 Spring Boot 自动配置注册 pgvector 实现。
     */
    @Test
    void registersPgVectorStore() throws IOException {
        String imports;
        try (var inputStream = getClass().getClassLoader()
                .getResourceAsStream(AUTO_CONFIGURATION_IMPORTS)) {
            assertThat(inputStream).isNotNull();
            imports = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(imports).contains(HaozGptVectorAutoConfiguration.class.getName());

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HaozGptVectorAutoConfiguration.class))
                .withPropertyValues("haozgpt.vector.dimension=3")
                .withBean(
                        JdbcTemplate.class,
                        () -> new JdbcTemplate(new DriverManagerDataSource()))
                .run(context -> {
                    assertThat(context).hasSingleBean(VectorStore.class);
                    assertThat(context.getBean(VectorStore.class))
                            .isInstanceOf(PgVectorStore.class);
                    assertThat(context.getBean(VectorStore.class).dimension()).isEqualTo(3);
                });
    }
}
