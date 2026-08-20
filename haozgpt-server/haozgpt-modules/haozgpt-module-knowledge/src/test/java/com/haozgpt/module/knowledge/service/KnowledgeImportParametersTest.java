package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.module.knowledge.document.ChunkStrategy;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class KnowledgeImportParametersTest {

    private final JsonMapper objectMapper = JsonMapper.builder().build();

    /**
     * 验证指定分隔符按字面竖线拆分，不把正则符号解释为表达式。
     */
    @Test
    void parsesLiteralDelimiterText() {
        assertThat(KnowledgeImportParameters.parseDelimiterText("。|\\n|[]|。"))
                .containsExactly("。", "\\n", "[]");
    }

    /**
     * 验证不同处理方式的模型参数边界。
     */
    @Test
    void validatesProcessingModeAndModel() {
        assertThatThrownBy(() -> new KnowledgeImportParameters(
                        "QA",
                        ChunkStrategy.PARAGRAPH,
                        800,
                        80,
                        java.util.List.of(),
                        null))
                .hasMessageContaining("对话模型");
        assertThatThrownBy(() -> new KnowledgeImportParameters(
                        "CHUNK",
                        ChunkStrategy.PARAGRAPH,
                        800,
                        80,
                        java.util.List.of(),
                        7L))
                .hasMessageContaining("不能配置");
        assertThatThrownBy(() -> new KnowledgeImportParameters(
                        "CHUNK",
                        ChunkStrategy.DELIMITER,
                        800,
                        80,
                        java.util.List.of(),
                        null))
                .hasMessageContaining("分隔符");
    }

    /**
     * 验证参数快照可以恢复为等价的规范化对象。
     */
    @Test
    void roundTripsJsonSnapshot() {
        KnowledgeImportParameters source = new KnowledgeImportParameters(
                "CHUNK",
                ChunkStrategy.LENGTH,
                1200,
                100,
                java.util.List.of(),
                null);

        KnowledgeImportParameters restored = KnowledgeImportParameters.fromJson(
                objectMapper,
                "CHUNK",
                "LENGTH",
                source.toJson(objectMapper),
                null);

        assertThat(restored).isEqualTo(source);
    }
}
