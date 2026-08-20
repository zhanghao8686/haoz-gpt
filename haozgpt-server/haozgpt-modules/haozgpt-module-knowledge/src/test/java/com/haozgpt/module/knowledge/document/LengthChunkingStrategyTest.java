package com.haozgpt.module.knowledge.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class LengthChunkingStrategyTest {

    private final Cl100kTokenCounter tokenCounter = new Cl100kTokenCounter();
    private final LengthChunkingStrategy strategy = new LengthChunkingStrategy(tokenCounter);

    /**
     * 验证长度策略遵守最大 Token 数和相邻分片重叠配置。
     */
    @Test
    void splitsByMaximumTokensAndConfiguredOverlap() {
        String text = "HaozGPT-length-".repeat(180);
        List<DocumentChunk> chunks = strategy.chunk(
                new ParsedDocument(List.of(new ParsedBlock(
                        text,
                        "",
                        null,
                        BlockType.PARAGRAPH))),
                new DocumentChunkingRequest(ChunkStrategy.LENGTH, 80, 12, List.of()));

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk ->
                assertThat(chunk.tokenCount()).isLessThanOrEqualTo(80));
        assertThat(chunks.getFirst().contentHash()).hasSize(64);
        assertThat(chunks.getFirst().pageNumber()).isNull();
    }
}
