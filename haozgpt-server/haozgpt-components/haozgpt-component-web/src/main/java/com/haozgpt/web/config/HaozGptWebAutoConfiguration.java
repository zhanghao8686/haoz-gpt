package com.haozgpt.web.config;

import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class HaozGptWebAutoConfiguration {

    /**
     * 注册请求 ID 过滤器。
     *
     * @return 请求 ID 过滤器
     */
    @Bean
    @ConditionalOnMissingBean
    public HaozGptRequestIdFilter haozGptRequestIdFilter() {
        return new HaozGptRequestIdFilter();
    }

    /**
     * 注册统一 Problem Details 异常处理器。
     *
     * @return 统一异常处理器
     */
    @Bean
    @ConditionalOnMissingBean
    public HaozGptProblemDetailsHandler haozGptProblemDetailsHandler() {
        return new HaozGptProblemDetailsHandler();
    }

    /**
     * 创建管理接口 OpenAPI 分组。
     *
     * @return 管理接口分组
     */
    @Bean
    public GroupedOpenApi adminOpenApi() {
        return groupedOpenApi("admin", "/api/admin/v1/**", "adminSession");
    }

    /**
     * 创建公开聊天接口 OpenAPI 分组。
     *
     * @return 公开接口分组
     */
    @Bean
    public GroupedOpenApi publicOpenApi() {
        return groupedOpenApi("public", "/api/public/v1/**", null);
    }

    /**
     * 创建开放 Agent 接口 OpenAPI 分组。
     *
     * @return 开放 Agent 接口分组
     */
    @Bean
    public GroupedOpenApi openAgentOpenApi() {
        return groupedOpenApi("open-agent", "/api/open/v1/**", "bearerToken");
    }

    /**
     * 定义管理员会话和 Bearer Token 两种认证方案。
     *
     * @return OpenAPI 公共配置
     */
    @Bean
    @ConditionalOnMissingBean
    public OpenAPI haozGptOpenApi() {
        SecurityScheme adminSession = new SecurityScheme()
                .type(SecurityScheme.Type.APIKEY)
                .in(SecurityScheme.In.COOKIE)
                .name("HAOZGPT_SESSION")
                .description("管理员会话");
        SecurityScheme bearerToken = new SecurityScheme()
                .type(SecurityScheme.Type.HTTP)
                .scheme("bearer")
                .bearerFormat("Bearer Token")
                .description("开放 Agent API Token");
        return new OpenAPI().components(new Components()
                .addSecuritySchemes("adminSession", adminSession)
                .addSecuritySchemes("bearerToken", bearerToken));
    }

    /**
     * 创建指定路径的 OpenAPI 分组。
     *
     * @param group 分组名称
     * @param path 接口路径表达式
     * @param securitySchemeName 可选认证方案名称
     * @return OpenAPI 分组
     */
    private GroupedOpenApi groupedOpenApi(String group, String path, String securitySchemeName) {
        GroupedOpenApi.Builder builder = GroupedOpenApi.builder()
                .group(group)
                .pathsToMatch(path);
        if (securitySchemeName != null) {
            builder.addOpenApiCustomizer(openApi ->
                    openApi.addSecurityItem(new SecurityRequirement().addList(securitySchemeName)));
        }
        return builder.build();
    }
}
