package com.haozgpt.module.system.api;

import java.util.List;

/**
 * 供知识和 Agent 模块读取外部服务配置的稳定边界。
 */
public interface ExternalServiceConfigurationApi {

    /**
     * 查询指定类型下已启用的脱敏配置。
     *
     * @param serviceType 外部服务类型
     * @return 已启用配置快照
     */
    List<ExternalServiceConfigurationSnapshot> listEnabled(String serviceType);

    /**
     * 读取一份已启用的脱敏配置快照。
     *
     * @param configurationId 配置主键
     * @param expectedServiceType 期望服务类型
     * @return 脱敏配置快照
     */
    ExternalServiceConfigurationSnapshot snapshot(
            long configurationId,
            String expectedServiceType);

    /**
     * 只向后端适配器提供一份已启用的运行配置。
     *
     * @param configurationId 配置主键
     * @param expectedServiceType 期望服务类型
     * @return 含解密凭证的运行配置
     */
    ExternalServiceRuntimeConfiguration resolveRuntime(
            long configurationId,
            String expectedServiceType);
}
