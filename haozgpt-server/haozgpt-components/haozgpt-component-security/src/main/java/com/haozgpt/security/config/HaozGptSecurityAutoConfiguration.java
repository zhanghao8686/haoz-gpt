package com.haozgpt.security.config;

import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.security.core.Pbkdf2PasswordHasher;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import java.net.InetAddress;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(HaozGptSecurityProperties.class)
public class HaozGptSecurityAutoConfiguration {

    /**
     * 注册管理员密码哈希器。
     *
     * @return 密码哈希器
     */
    @Bean
    @ConditionalOnMissingBean
    public Pbkdf2PasswordHasher passwordHasher() {
        return new Pbkdf2PasswordHasher();
    }

    /**
     * 使用部署主密钥创建凭证加密器，配置无效时阻止应用启动。
     *
     * @param properties 安全配置
     * @return 凭证加密器
     */
    @Bean
    @ConditionalOnMissingBean
    public AesGcmCredentialCipher credentialCipher(HaozGptSecurityProperties properties) {
        return AesGcmCredentialCipher.fromBase64(properties.masterKey());
    }

    /**
     * 注册工具、Webhook 和外部服务共用的公网 HTTP 目标策略。
     *
     * @param allowedHosts 逗号分隔的部署允许主机
     * @return 公网 HTTP 目标策略
     */
    @Bean
    @ConditionalOnMissingBean
    public PublicHttpTargetPolicy publicHttpTargetPolicy(
            @Value(
                    "${haozgpt.outbound.allowed-hosts:"
                            + "${haozgpt.agent.http-tool.allowed-hosts:}}")
            String allowedHosts) {
        return new PublicHttpTargetPolicy(
                PublicHttpTargetPolicy.parseHosts(allowedHosts),
                InetAddress::getAllByName);
    }

    /**
     * 注册管理员会话和请求来源拦截器。
     *
     * @param properties 安全配置
     * @return MVC 配置
     */
    @Bean
    public WebMvcConfigurer adminSessionWebMvcConfigurer(HaozGptSecurityProperties properties) {
        AdminSessionInterceptor interceptor =
                new AdminSessionInterceptor(properties.requiredPublicOrigin());
        return new WebMvcConfigurer() {
            /**
             * 保护全部管理接口，并由拦截器放行登录入口。
             *
             * @param registry 拦截器注册器
             */
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(interceptor).addPathPatterns("/api/admin/v1/**");
            }
        };
    }
}
