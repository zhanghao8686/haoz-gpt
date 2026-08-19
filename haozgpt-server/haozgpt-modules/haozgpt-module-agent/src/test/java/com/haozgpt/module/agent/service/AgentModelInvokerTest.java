package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.ai.core.ModelClientRegistry;
import com.haozgpt.ai.core.model.ChatMessage;
import com.haozgpt.ai.core.model.ChatRequest;
import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.ai.core.port.ChatModelClient;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AgentModelInvokerTest {

    private final ModelRuntimeConfigurationService configurationService =
            mock(ModelRuntimeConfigurationService.class);
    private final ModelClientRegistry registry = mock(ModelClientRegistry.class);
    private final ChatModelClient chatClient = mock(ChatModelClient.class);
    private final AgentModelInvoker invoker =
            new AgentModelInvoker(configurationService, registry);

    /**
     * 验证最终对话模型会收到最近会话和当前用户问题。
     */
    @Test
    void chatsWithRecentConversation() {
        when(configurationService.resolve(7L)).thenReturn(new ModelRuntimeConfiguration(
                7L,
                "OPENAI_COMPATIBLE",
                "CHAT",
                "https://models.example.com/v1",
                "test-key",
                "chat-model",
                null,
                null,
                Map.of()));
        when(registry.chat(ProviderType.OPENAI_COMPATIBLE)).thenReturn(chatClient);
        when(chatClient.chatStream(any(), any(), any()))
                .thenReturn(new ChatResult("回答"));

        invoker.chat(
                7L,
                "回答用户问题",
                "当前问题",
                List.of(
                        new ChatMessage("user", "上一轮问题"),
                        new ChatMessage("assistant", "上一轮回答")),
                delta -> {
                });

        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatClient).chatStream(any(), requestCaptor.capture(), any());
        assertThat(requestCaptor.getValue().messages())
                .extracting(ChatMessage::role)
                .containsExactly("system", "user", "assistant", "user");
        assertThat(requestCaptor.getValue().messages().getLast().content())
                .isEqualTo("当前问题");
    }

    /**
     * 验证问题优化使用当前 Agent 对话模型、最近对话和原始问题。
     */
    @Test
    void optimizesQuestionWithBoundedConversation() {
        when(configurationService.resolve(7L)).thenReturn(new ModelRuntimeConfiguration(
                7L,
                "OPENAI_COMPATIBLE",
                "CHAT",
                "https://models.example.com/v1",
                "test-key",
                "chat-model",
                null,
                null,
                Map.of()));
        when(registry.chat(ProviderType.OPENAI_COMPATIBLE)).thenReturn(chatClient);
        when(chatClient.chat(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new ChatResult("  HaozGPT 如何配置 MinIO？  "));

        String optimized = invoker.optimizeQuestion(
                7L,
                "它怎么配置？",
                List.of(
                        new ChatMessage("user", "我在配置对象存储。"),
                        new ChatMessage("assistant", "可以使用 MinIO。")));

        assertThat(optimized).isEqualTo("HaozGPT 如何配置 MinIO？");
        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatClient).chat(org.mockito.ArgumentMatchers.any(), requestCaptor.capture());
        assertThat(requestCaptor.getValue().messages())
                .extracting(ChatMessage::role)
                .containsExactly("system", "user", "assistant", "user");
        assertThat(requestCaptor.getValue().messages().getLast().content())
                .contains("它怎么配置？");
    }
}
