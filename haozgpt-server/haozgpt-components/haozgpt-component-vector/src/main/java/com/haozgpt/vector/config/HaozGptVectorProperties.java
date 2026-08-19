package com.haozgpt.vector.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("haozgpt.vector")
public record HaozGptVectorProperties(int dimension) {

    public static final int DEFAULT_DIMENSION = 1024;

    /**
     * 返回部署级向量维度。
     *
     * @return 正整数向量维度
     */
    public int requiredDimension() {
        if (dimension <= 0) {
            throw new IllegalStateException("向量维度必须为正整数");
        }
        return dimension;
    }
}
