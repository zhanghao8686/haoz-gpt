package com.haozgpt.ai.core.port;

import com.haozgpt.ai.core.model.EmbeddingRequest;
import com.haozgpt.ai.core.model.EmbeddingResult;
import com.haozgpt.ai.core.model.ModelClientConfig;

public interface EmbeddingModelClient extends ModelClient {

    /**
     * 调用 Embedding 模型。
     *
     * @param config 模型运行配置
     * @param request 平台内部 Embedding 请求
     * @return 平台内部 Embedding 结果
     */
    EmbeddingResult embed(ModelClientConfig config, EmbeddingRequest request);
}
