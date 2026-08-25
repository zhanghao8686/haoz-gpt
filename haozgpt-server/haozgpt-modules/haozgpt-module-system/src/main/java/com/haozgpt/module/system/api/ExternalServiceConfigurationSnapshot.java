package com.haozgpt.module.system.api;

import java.util.Map;

/**
 * 不包含凭证和供应商响应的外部服务固定快照。
 *
 * @param id 配置主键
 * @param name 配置名称
 * @param serviceType 服务类型
 * @param providerCode 编译期适配器编码
 * @param baseUrl 服务基础地址
 * @param configSchemaVersion 配置结构版本
 * @param config 非敏感设置
 */
public record ExternalServiceConfigurationSnapshot(
        long id,
        String name,
        String serviceType,
        String providerCode,
        String baseUrl,
        int configSchemaVersion,
        Map<String, Object> config) {
}
