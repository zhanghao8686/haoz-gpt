package com.haozgpt.ai.config;

import com.haozgpt.ai.adapter.bailian.BailianModelClient;
import com.haozgpt.ai.adapter.openai.OpenAiCompatibleModelClient;
import com.haozgpt.ai.core.ModelClientRegistry;
import com.haozgpt.ai.core.port.ModelClient;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.ObjectMapper;

@AutoConfiguration
public class HaozGptAiAutoConfiguration {

    static final String MODEL_HTTP_CLIENT_BEAN_NAME = "haozGptModelHttpClient";

    /**
     * 创建连接超时为十秒的共享模型 HTTP 客户端。
     *
     * @return JDK HTTP 客户端
     */
    @Bean(MODEL_HTTP_CLIENT_BEAN_NAME)
    @ConditionalOnMissingBean(name = MODEL_HTTP_CLIENT_BEAN_NAME)
    public HttpClient haozGptModelHttpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 在应用未提供 Jackson 编解码器时创建默认实例。
     *
     * @return Jackson 编解码器
     */
    @Bean
    @ConditionalOnMissingBean
    public ObjectMapper haozGptAiObjectMapper() {
        return new ObjectMapper();
    }

    /**
     * 注册 OpenAI-compatible 模型客户端。
     *
     * @param httpClient 共享模型 HTTP 客户端
     * @param objectMapper Jackson 编解码器
     * @return OpenAI-compatible 模型客户端
     */
    @Bean
    @ConditionalOnMissingBean
    public OpenAiCompatibleModelClient openAiCompatibleModelClient(
            @Qualifier(MODEL_HTTP_CLIENT_BEAN_NAME) HttpClient httpClient,
            ObjectMapper objectMapper) {
        return new OpenAiCompatibleModelClient(httpClient, objectMapper);
    }

    /**
     * 注册百炼模型客户端。
     *
     * @param httpClient 共享模型 HTTP 客户端
     * @param objectMapper Jackson 编解码器
     * @return 百炼模型客户端
     */
    @Bean
    @ConditionalOnMissingBean
    public BailianModelClient bailianModelClient(
            @Qualifier(MODEL_HTTP_CLIENT_BEAN_NAME) HttpClient httpClient,
            ObjectMapper objectMapper) {
        return new BailianModelClient(httpClient, objectMapper);
    }

    /**
     * 创建可按供应商和能力获取客户端的真实注册表。
     *
     * @param clients Spring 已装配的模型客户端
     * @return 模型客户端注册表
     */
    @Bean
    @ConditionalOnMissingBean
    public ModelClientRegistry modelClientRegistry(List<ModelClient> clients) {
        return new ModelClientRegistry(clients);
    }
}
