package com.haozgpt.ai.core.port;

import com.haozgpt.ai.core.model.ModelCapability;
import com.haozgpt.ai.core.model.ProviderType;
import java.util.Set;

public interface ModelClient {

    /**
     * 返回适配器对应的供应商。
     *
     * @return 供应商类型
     */
    ProviderType providerType();

    /**
     * 返回适配器真实支持的模型能力。
     *
     * @return 不可变能力集合
     */
    Set<ModelCapability> supportedCapabilities();
}
