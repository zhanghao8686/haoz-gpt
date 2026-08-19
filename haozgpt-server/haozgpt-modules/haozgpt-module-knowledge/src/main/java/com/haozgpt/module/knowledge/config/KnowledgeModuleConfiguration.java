package com.haozgpt.module.knowledge.config;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class KnowledgeModuleConfiguration {

    /**
     * 创建知识任务租约心跳执行器。
     *
     * @return 单线程心跳执行器
     */
    @Bean(name = "knowledgeJobHeartbeatExecutor", destroyMethod = "shutdown")
    public ScheduledExecutorService knowledgeJobHeartbeatExecutor() {
        return Executors.newSingleThreadScheduledExecutor(
                Thread.ofVirtual().name("knowledge-job-heartbeat-", 0).factory());
    }
}
