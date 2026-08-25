package com.haozgpt.module.system.config;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.service.AdminAuthenticationService;
import com.haozgpt.module.system.service.OpenApiAccessLogService;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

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

    /**
     * 为开放 API 注册访问日志和独立 Bearer Key 认证拦截器。
     *
     * @param authorizationApi 开放认证 API
     * @param accessLogService 开放访问日志服务
     * @return MVC 配置
     */
    @Bean
    public WebMvcConfigurer openApiAuthenticationWebMvcConfigurer(
            OpenApiAuthorizationApi authorizationApi,
            OpenApiAccessLogService accessLogService) {
        OpenApiAccessLogInterceptor accessLogInterceptor =
                new OpenApiAccessLogInterceptor(accessLogService);
        OpenApiAuthenticationInterceptor authenticationInterceptor =
                new OpenApiAuthenticationInterceptor(authorizationApi);
        return new WebMvcConfigurer() {
            /**
             * 保护全部版本化开放接口。
             *
             * @param registry 拦截器注册器
             */
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(accessLogInterceptor)
                        .addPathPatterns("/api/open/v1/**");
                registry.addInterceptor(authenticationInterceptor)
                        .addPathPatterns("/api/open/v1/**");
            }
        };
    }
}
