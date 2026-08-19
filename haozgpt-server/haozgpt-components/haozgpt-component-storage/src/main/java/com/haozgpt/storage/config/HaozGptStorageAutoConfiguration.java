package com.haozgpt.storage.config;

import com.haozgpt.storage.adapter.minio.MinioObjectStorage;
import com.haozgpt.storage.core.port.ObjectStorage;
import io.minio.MinioClient;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@EnableConfigurationProperties(HaozGptStorageProperties.class)
@ConditionalOnProperty(prefix = "haozgpt.storage", name = "type", havingValue = "MINIO")
public class HaozGptStorageAutoConfiguration {

    /**
     * 根据部署属性创建 MinIO 客户端。
     *
     * @param properties 对象存储配置
     * @return MinIO 客户端
     */
    @Bean
    @ConditionalOnMissingBean
    public MinioClient minioClient(HaozGptStorageProperties properties) {
        if (properties.requiredType() != com.haozgpt.storage.core.model.StorageType.MINIO) {
            throw new IllegalStateException("首版只支持 MINIO 对象存储");
        }
        return MinioClient.builder()
                .endpoint(properties.requiredEndpoint())
                .credentials(
                        properties.requiredAccessKey(),
                        properties.requiredSecretKey())
                .build();
    }

    /**
     * 将 MinIO 适配器装配为业务模块依赖的对象存储端口。
     *
     * @param minioClient MinIO 客户端
     * @param properties 对象存储配置
     * @return 对象存储端口
     */
    @Bean
    @ConditionalOnMissingBean(ObjectStorage.class)
    public ObjectStorage objectStorage(
            MinioClient minioClient,
            HaozGptStorageProperties properties) {
        return new MinioObjectStorage(minioClient, properties.requiredBucket());
    }
}
