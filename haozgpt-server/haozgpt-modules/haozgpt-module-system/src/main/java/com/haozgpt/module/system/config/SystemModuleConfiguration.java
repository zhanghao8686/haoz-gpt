package com.haozgpt.module.system.config;

import com.haozgpt.module.system.service.AdminAuthenticationService;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AdminInitializationProperties.class)
public class SystemModuleConfiguration {

    /**
     * 在数据库迁移完成后初始化唯一管理员。
     *
     * @param authenticationService 管理员认证服务
     * @param properties 初始化配置
     * @return 应用启动任务
     */
    @Bean
    public ApplicationRunner administratorInitializer(
            AdminAuthenticationService authenticationService,
            AdminInitializationProperties properties) {
        return arguments -> {
            if (properties.isInitializationEnabled()) {
                authenticationService.initializeAdministrator(
                        properties.username(),
                        properties.password());
            }
        };
    }
}
