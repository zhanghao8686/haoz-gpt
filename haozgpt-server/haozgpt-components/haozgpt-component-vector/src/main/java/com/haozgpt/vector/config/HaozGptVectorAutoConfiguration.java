package com.haozgpt.vector.config;

import com.haozgpt.vector.adapter.pgvector.PgVectorStore;
import com.haozgpt.vector.core.port.VectorStore;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

@AutoConfiguration
@EnableConfigurationProperties(HaozGptVectorProperties.class)
public class HaozGptVectorAutoConfiguration {

    /**
     * 将 pgvector 适配器装配为业务模块依赖的向量存储端口。
     *
     * @param jdbcTemplate Spring JDBC 模板
     * @param properties 向量存储配置
     * @return 向量存储端口
     */
    @Bean
    @ConditionalOnMissingBean(VectorStore.class)
    public VectorStore vectorStore(
            JdbcTemplate jdbcTemplate,
            HaozGptVectorProperties properties) {
        return new PgVectorStore(jdbcTemplate, properties.requiredDimension());
    }
}
