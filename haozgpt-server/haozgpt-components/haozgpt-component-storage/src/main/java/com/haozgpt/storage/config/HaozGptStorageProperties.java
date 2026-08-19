package com.haozgpt.storage.config;

import com.haozgpt.storage.core.model.StorageType;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("haozgpt.storage")
public record HaozGptStorageProperties(
        StorageType type,
        String endpoint,
        String accessKey,
        String secretKey,
        String bucket) {

    /**
     * 返回必填的存储类型。
     *
     * @return 存储类型
     */
    public StorageType requiredType() {
        if (type == null) {
            throw new IllegalStateException("对象存储类型不能为空");
        }
        return type;
    }

    /**
     * 返回必填的 MinIO 地址。
     *
     * @return MinIO 地址
     */
    public String requiredEndpoint() {
        return requiredText(endpoint, "对象存储 Endpoint 不能为空");
    }

    /**
     * 返回必填的 MinIO Access Key。
     *
     * @return MinIO Access Key
     */
    public String requiredAccessKey() {
        return requiredText(accessKey, "对象存储 Access Key 不能为空");
    }

    /**
     * 返回必填的 MinIO Secret Key。
     *
     * @return MinIO Secret Key
     */
    public String requiredSecretKey() {
        return requiredText(secretKey, "对象存储 Secret Key 不能为空");
    }

    /**
     * 返回必填的默认存储桶。
     *
     * @return 默认存储桶
     */
    public String requiredBucket() {
        return requiredText(bucket, "对象存储 Bucket 不能为空");
    }

    /**
     * 输出配置摘要时隐藏访问凭证。
     *
     * @return 脱敏配置摘要
     */
    @Override
    public String toString() {
        return "HaozGptStorageProperties[type=%s, endpoint=%s, accessKey=***, secretKey=***, bucket=%s]"
                .formatted(type, endpoint, bucket);
    }

    /**
     * 校验并返回非空配置文本。
     *
     * @param value 配置值
     * @param message 缺失时的错误消息
     * @return 去除首尾空白后的配置值
     */
    private String requiredText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(message);
        }
        return value.trim();
    }
}
