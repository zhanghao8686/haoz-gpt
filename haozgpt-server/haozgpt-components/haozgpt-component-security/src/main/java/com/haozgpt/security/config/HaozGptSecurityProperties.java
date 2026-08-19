package com.haozgpt.security.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("haozgpt.security")
public record HaozGptSecurityProperties(String masterKey, String publicOrigin) {

    /**
     * 验证管理前端来源已配置。
     *
     * @return 去除首尾空白后的管理前端来源
     */
    public String requiredPublicOrigin() {
        if (publicOrigin == null || publicOrigin.isBlank()) {
            throw new IllegalStateException("管理前端来源不能为空");
        }
        return publicOrigin.trim();
    }
}
