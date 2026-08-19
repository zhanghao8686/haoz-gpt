package com.haozgpt.module.system.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("haozgpt.system.admin")
public record AdminInitializationProperties(
        Boolean initialize,
        String username,
        String password) {

    /**
     * 判断是否启用首次管理员初始化，未配置时默认启用。
     *
     * @return 是否启用初始化
     */
    public boolean isInitializationEnabled() {
        return initialize == null || initialize;
    }
}
