package com.haozgpt.module.knowledge.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class DelimiterChunkingStrategyTest {

    private final DelimiterChunkingStrategy strategy =
            new DelimiterChunkingStrategy(new Cl100kTokenCounter());

    /**
     * 验证自定义分隔符按普通文本匹配，不执行正则表达式。
     */
    @Test
    void splitsByLiteralDelimiters() {
        List<DocumentChunk> chunks = strategy.chunk(
                new ParsedDocument(List.of(new ParsedBlock(
                        "第一段。第二段|第三段。",
                        "产品 / 说明",
                        3,
                        BlockType.PARAGRAPH))),
                new DocumentChunkingRequest(
                        ChunkStrategy.DELIMITER,
                        100,
                        0,
                        List.of("。", "|")));

        assertThat(chunks)
                .extracting(DocumentChunk::content)
                .containsExactly("第一段。", "第二段|", "第三段。");
        assertThat(chunks)
                .allSatisfy(chunk -> {
                    assertThat(chunk.headingPath()).isEqualTo("产品 / 说明");
                    assertThat(chunk.pageNumber()).isEqualTo(3);
                });
    }

    /**
     * 验证相同输入和参数生成稳定的顺序与内容哈希。
     */
    @Test
    void producesStablePositionAndHash() {
        ParsedDocument document = new ParsedDocument(List.of(new ParsedBlock(
                "甲。乙。",
                "",
                null,
                BlockType.PARAGRAPH)));
        DocumentChunkingRequest request =
                new DocumentChunkingRequest(ChunkStrategy.DELIMITER, 100, 0, List.of("。"));

        assertThat(strategy.chunk(document, request))
                .isEqualTo(strategy.chunk(document, request));
    }
}
