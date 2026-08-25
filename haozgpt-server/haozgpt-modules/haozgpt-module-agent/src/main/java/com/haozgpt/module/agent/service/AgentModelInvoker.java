package com.haozgpt.module.agent.service;

import com.haozgpt.ai.core.ModelClientRegistry;
import com.haozgpt.ai.core.model.ChatMessage;
import com.haozgpt.ai.core.model.ChatRequest;
import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.ai.core.model.ModelCapability;
import com.haozgpt.ai.core.model.ModelClientConfig;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.IntentRouteDefinition;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;

@Service
public class AgentModelInvoker {

    private static final String QUESTION_OPTIMIZATION_PROMPT =
            "根据最近对话补全当前问题中的指代，输出一个可独立理解的检索问题。"
                    + "只输出补全后的问题，不回答问题，不添加解释。";

    private final ModelRuntimeConfigurationService configurationService;
    private final ModelClientRegistry modelClientRegistry;

    /**
     * 创建 Agent 对话模型调用器。
     *
     * @param configurationService 模型运行配置服务
     * @param modelClientRegistry 模型客户端注册表
     */
    public AgentModelInvoker(
            ModelRuntimeConfigurationService configurationService,
            ModelClientRegistry modelClientRegistry) {
        this.configurationService = configurationService;
        this.modelClientRegistry = modelClientRegistry;
    }

    /**
     * 调用对话模型并逐段转发文本增量。
     *
     * @param modelConfigId 对话模型主键
     * @param systemPrompt 系统提示词
     * @param userPrompt 用户与上游上下文
     * @param recentConversation 受限最近对话
     * @param deltaConsumer 文本增量接收器
     * @return 完整回答
     */
    public ChatResult chat(
            long modelConfigId,
            String systemPrompt,
            String userPrompt,
            List<ChatMessage> recentConversation,
            Consumer<String> deltaConsumer) {
        ModelRuntimeConfiguration runtime = requireChatModel(modelConfigId);
        java.util.ArrayList<ChatMessage> messages = new java.util.ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(new ChatMessage("system", systemPrompt));
        }
        if (recentConversation != null) {
            messages.addAll(recentConversation);
        }
        messages.add(new ChatMessage("user", userPrompt));
        return modelClientRegistry
                .chat(ProviderType.valueOf(runtime.providerType()))
                .chatStream(
                        toClientConfig(runtime),
                        new ChatRequest(messages),
                        deltaConsumer);
    }

    /**
     * 使用当前 Agent 对话模型将上下文相关问题补全为独立检索问题。
     *
     * @param modelConfigId 当前 Agent 对话模型主键
     * @param query 原始问题
     * @param recentConversation 受限最近对话
     * @return 补全后的问题
     */
    public String optimizeQuestion(
            long modelConfigId,
            String query,
            List<ChatMessage> recentConversation) {
        ModelRuntimeConfiguration runtime = requireChatModel(modelConfigId);
        java.util.ArrayList<ChatMessage> messages = new java.util.ArrayList<>();
        messages.add(new ChatMessage("system", QUESTION_OPTIMIZATION_PROMPT));
        if (recentConversation != null) {
            messages.addAll(recentConversation);
        }
        messages.add(new ChatMessage("user", "当前问题：" + query));
        String optimized = modelClientRegistry
                .chat(ProviderType.valueOf(runtime.providerType()))
                .chat(toClientConfig(runtime), new ChatRequest(messages))
                .content()
                .trim();
        if (optimized.isBlank() || optimized.length() > 4000) {
            throw new IllegalStateException("问题优化模型返回无效结果");
        }
        return optimized;
    }

    /**
     * 使用对话模型从固定候选中识别一个意图编码。
     *
     * @param modelConfigId 意图识别模型主键
     * @param message 用户消息
     * @param routes 可选意图路由
     * @return 模型返回的意图编码
     */
    public String detectIntent(
            long modelConfigId,
            String message,
            List<IntentRouteDefinition> routes) {
        ModelRuntimeConfiguration runtime = requireChatModel(modelConfigId);
        StringBuilder candidates = new StringBuilder();
        for (IntentRouteDefinition route : routes) {
            candidates.append(route.intentCode())
                    .append("：")
                    .append(route.name());
            if (route.description() != null && !route.description().isBlank()) {
                candidates.append("，").append(route.description());
            }
            candidates.append('\n');
        }
        ArrayList<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatMessage(
                "system",
                "从候选意图中选择最符合用户消息的一项。"
                        + "只输出意图编码；无法判断时输出 NONE，不添加解释。\n候选意图：\n"
                        + candidates));
        messages.add(new ChatMessage("user", message));
        String result = modelClientRegistry
                .chat(ProviderType.valueOf(runtime.providerType()))
                .chat(toClientConfig(runtime), new ChatRequest(messages))
                .content()
                .trim();
        return result.length() > 64 ? "NONE" : result;
    }

    /**
     * 解析并校验对话模型配置。
     *
     * @param modelConfigId 模型配置主键
     * @return 对话模型运行配置
     */
    private ModelRuntimeConfiguration requireChatModel(long modelConfigId) {
        ModelRuntimeConfiguration runtime = configurationService.resolve(modelConfigId);
        if (!"CHAT".equals(runtime.capability())) {
            throw new IllegalArgumentException("Agent 节点只能调用对话模型");
        }
        return runtime;
    }

    /**
     * 转换为模型组件统一配置。
     *
     * @param runtime 模型运行配置
     * @return 模型客户端配置
     */
    private ModelClientConfig toClientConfig(ModelRuntimeConfiguration runtime) {
        return new ModelClientConfig(
                ProviderType.valueOf(runtime.providerType()),
                ModelCapability.CHAT,
                runtime.baseUrl(),
                runtime.apiKey(),
                runtime.modelName(),
                runtime.endpointOverride());
    }
}
