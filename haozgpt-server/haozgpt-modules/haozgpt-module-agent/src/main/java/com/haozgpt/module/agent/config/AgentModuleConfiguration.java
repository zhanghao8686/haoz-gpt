package com.haozgpt.module.agent.config;

import com.haozgpt.module.agent.workflow.WorkflowExecutor;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class AgentModuleConfiguration {

    /**
     * 创建工作流运行和节点调用共用的虚拟线程执行器。
     *
     * @return 虚拟线程执行器
     */
    @Bean(destroyMethod = "close")
    public ExecutorService agentRunExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * 创建首版无环工作流执行器。
     *
     * @param agentRunExecutor 虚拟线程执行器
     * @return 工作流执行器
     */
    @Bean
    public WorkflowExecutor workflowExecutor(
            @Qualifier("agentRunExecutor")
            ExecutorService agentRunExecutor) {
        return new WorkflowExecutor(
                agentRunExecutor,
                Duration.ofMinutes(10),
                Duration.ofMinutes(6));
    }
}
