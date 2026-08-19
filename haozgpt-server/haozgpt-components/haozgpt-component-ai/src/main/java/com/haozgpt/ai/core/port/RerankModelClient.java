package com.haozgpt.ai.core.port;

import com.haozgpt.ai.core.model.ModelClientConfig;
import com.haozgpt.ai.core.model.RerankRequest;
import com.haozgpt.ai.core.model.RerankResult;

public interface RerankModelClient extends ModelClient {

    /**
     * 调用 Rerank 模型。
     *
     * @param config 模型运行配置
     * @param request 平台内部重排请求
     * @return 平台内部重排结果
     */
    RerankResult rerank(ModelClientConfig config, RerankRequest request);
}
