package com.haozgpt.ai.core.port;

import com.haozgpt.ai.core.model.ChatRequest;
import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.ai.core.model.ModelClientConfig;
import java.util.function.Consumer;

public interface ChatModelClient extends ModelClient {

    /**
     * 调用对话模型。
     *
     * @param config 模型运行配置
     * @param request 平台内部对话请求
     * @return 平台内部对话结果
     */
    ChatResult chat(ModelClientConfig config, ChatRequest request);

    /**
     * 流式调用对话模型；不支持原生流式协议的实现使用完整结果作为单个增量。
     *
     * @param config 模型运行配置
     * @param request 平台内部对话请求
     * @param deltaConsumer 文本增量接收器
     * @return 平台内部完整对话结果
     */
    default ChatResult chatStream(
            ModelClientConfig config,
            ChatRequest request,
            Consumer<String> deltaConsumer) {
        ChatResult result = chat(config, request);
        deltaConsumer.accept(result.content());
        return result;
    }
}
