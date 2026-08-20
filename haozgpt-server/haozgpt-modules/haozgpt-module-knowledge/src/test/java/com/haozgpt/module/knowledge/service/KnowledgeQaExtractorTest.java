package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.haozgpt.ai.core.model.ChatResult;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class KnowledgeQaExtractorTest {

    private final KnowledgeModelInvoker modelInvoker = mock(KnowledgeModelInvoker.class);
    private final KnowledgeQaExtractor extractor =
            new KnowledgeQaExtractor(modelInvoker, JsonMapper.builder().build());

    /**
     * 验证有效问答和空字段问答被分别处理，并保留可追踪请求标识。
     */
    @Test
    void extractsValidPairsAndCountsInvalidItems() {
        when(modelInvoker.chat(any(Long.class), any(List.class)))
                .thenReturn(new ChatResult(
                        """
                        [
                          {"question":"产品支持什么格式？","answer":"支持 Markdown。"},
                          {"question":"","answer":"没有问题"}
                        ]
                        """,
                        "test-model",
                        "stop",
                        null,
                        null,
                        "provider-request-1",
                        null,
                        null));

        var result = extractor.extract(7L, "产品文档");

        assertThat(result.pairs())
                .containsExactly(new KnowledgeQaExtractor.QaPair(
                        "产品支持什么格式？",
                        "支持 Markdown。"));
        assertThat(result.invalidItemCount()).isOne();
        assertThat(result.requestId()).isEqualTo("provider-request-1");
    }

    /**
     * 验证模型异常只暴露请求标识，不泄露原始响应或异常文本。
     */
    @Test
    void sanitizesModelFailureWithRequestId() {
        when(modelInvoker.chat(any(Long.class), any(List.class)))
                .thenThrow(new IllegalStateException("secret-provider-response"));

        assertThatThrownBy(() -> extractor.extract(7L, "产品文档"))
                .isInstanceOf(KnowledgeQaExtractor.QaExtractionException.class)
                .satisfies(exception -> {
                    var qaException =
                            (KnowledgeQaExtractor.QaExtractionException) exception;
                    assertThat(qaException.requestId()).isNotBlank();
                    assertThat(qaException.getMessage())
                            .doesNotContain("secret-provider-response");
                });
    }

    /**
     * 验证代码块包裹的 JSON 可以解析，非数组响应会被固定错误拒绝。
     */
    @Test
    void acceptsJsonCodeFenceAndRejectsNonArray() {
        when(modelInvoker.chat(any(Long.class), any(List.class)))
                .thenReturn(new ChatResult("```json\n[]\n```"));
        assertThat(extractor.extract(7L, "产品文档").pairs()).isEmpty();

        when(modelInvoker.chat(any(Long.class), any(List.class)))
                .thenReturn(new ChatResult("{\"question\":\"x\"}"));
        assertThatThrownBy(() -> extractor.extract(7L, "产品文档"))
                .isInstanceOf(KnowledgeQaExtractor.QaExtractionException.class);
    }
}
