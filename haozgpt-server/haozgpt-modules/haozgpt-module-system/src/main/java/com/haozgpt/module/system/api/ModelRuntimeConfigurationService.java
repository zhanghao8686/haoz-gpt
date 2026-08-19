package com.haozgpt.module.system.api;

public interface ModelRuntimeConfigurationService {

    /**
     * 解析只供服务端模型调用使用的完整运行配置。
     *
     * @param modelConfigId 模型配置主键
     * @return 模型运行配置
     */
    ModelRuntimeConfiguration resolve(long modelConfigId);
}
