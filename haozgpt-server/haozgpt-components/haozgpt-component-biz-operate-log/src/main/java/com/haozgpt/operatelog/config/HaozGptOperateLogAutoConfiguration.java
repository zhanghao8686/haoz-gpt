package com.haozgpt.operatelog.config;

import com.haozgpt.operatelog.core.OperateLogRecorder;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

@AutoConfiguration
public class HaozGptOperateLogAutoConfiguration {

    /**
     * 注册与业务事务同步提交的操作日志记录器。
     *
     * @param jdbcClient JDBC 客户端
     * @param objectMapper JSON 编解码器
     * @return 操作日志记录器
     */
    @Bean
    @ConditionalOnMissingBean
    public OperateLogRecorder operateLogRecorder(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper) {
        return new OperateLogRecorder(jdbcClient, objectMapper);
    }
}
