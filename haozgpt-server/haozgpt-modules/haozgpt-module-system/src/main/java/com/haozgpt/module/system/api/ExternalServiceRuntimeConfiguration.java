package com.haozgpt.module.system.api;

import java.util.Map;

/**
 * 只供后端编译期适配器使用的外部服务运行配置。
 *
 * @param id 配置主键
 * @param serviceType 服务类型
 * @param providerCode 编译期适配器编码
 * @param baseUrl 服务基础地址
 * @param configSchemaVersion 配置结构版本
 * @param config 非敏感设置
 * @param credential 解密后的服务凭证
 */
public record ExternalServiceRuntimeConfiguration(
        long id,
        String serviceType,
        String providerCode,
        String baseUrl,
        int configSchemaVersion,
        Map<String, Object> config,
        String credential) {
}
