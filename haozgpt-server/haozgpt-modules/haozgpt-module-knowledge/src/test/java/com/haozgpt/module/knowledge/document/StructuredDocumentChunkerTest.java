package com.haozgpt.module.knowledge.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class StructuredDocumentChunkerTest {

    private final Cl100kTokenCounter tokenCounter = new Cl100kTokenCounter();
    private final StructuredDocumentChunker chunker =
            new StructuredDocumentChunker(tokenCounter, 600, 800, 80);

    /**
     * 验证 Markdown 分片保留完整标题路径。
     */
    @Test
    void keepsHeadingPathForMarkdownChunks() {
        String markdown = """
                # 产品手册

                简介内容。

                ## 安装

                安装步骤。

                ### Linux

                Linux 安装说明。
                """;

        List<DocumentChunk> chunks = chunker.chunk(markdown, true);

        assertThat(chunks).isNotEmpty();
        assertThat(chunks)
                .anySatisfy(chunk -> {
                    assertThat(chunk.headingPath()).isEqualTo("产品手册 / 安装 / Linux");
                    assertThat(chunk.content()).contains("Linux 安装说明");
                });
    }

    /**
     * 验证普通文本按目标长度合并并保留不超过八十 Token 的重叠。
     */
    @Test
    void keepsBoundedOverlapForLongPlainText() {
        StringBuilder textBuilder = new StringBuilder();
        for (int index = 0; index < 1200; index++) {
            textBuilder.append("HaozGPT-segment-").append(index).append(' ');
        }

        List<DocumentChunk> chunks = chunker.chunk(textBuilder.toString(), false);

        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk ->
                assertThat(chunk.tokenCount())
                        .isLessThanOrEqualTo(800)
                        .isEqualTo(tokenCounter.count(chunk.content())));
        assertThat(chunks.getFirst().tokenCount()).isBetween(500, 800);

        String first = chunks.getFirst().content();
        String second = chunks.get(1).content();
        List<Integer> firstTokens = tokenCounter.encode(first);
        List<Integer> secondTokens = tokenCounter.encode(second);
        int overlap = longestSuffixPrefix(firstTokens, secondTokens);
        assertThat(overlap).isBetween(1, 80);
    }

    /**
     * 验证超过硬上限的表格和代码块会按行拆分。
     */
    @Test
    void splitsOversizedTablesAndCodeBlocksByLine() {
        String table = "| 列 | 值 |\n|---|---|\n"
                + "| item | " + "table-value ".repeat(30) + " |\n".repeat(70);
        String code = "```text\n" + ("code-line-" + "x".repeat(90) + "\n").repeat(120) + "```";

        List<DocumentChunk> chunks = chunker.chunk(
                "# 数据\n\n" + table + "\n\n# 代码\n\n" + code,
                true);

        assertThat(chunks.size()).isGreaterThan(2);
        assertThat(chunks).allSatisfy(chunk ->
                assertThat(chunk.tokenCount()).isLessThanOrEqualTo(800));
        assertThat(chunks).anySatisfy(chunk -> assertThat(chunk.content()).contains("| 列 | 值 |"));
        assertThat(chunks).anySatisfy(chunk -> assertThat(chunk.content()).contains("code-line-"));
    }

    /**
     * 计算前一分片尾部与后一分片头部的最长 Token 重叠。
     *
     * @param first 前一分片 Token
     * @param second 后一分片 Token
     * @return 重叠 Token 数
     */
    private int longestSuffixPrefix(List<Integer> first, List<Integer> second) {
        int maximum = Math.min(first.size(), second.size());
        for (int length = maximum; length > 0; length--) {
            if (first.subList(first.size() - length, first.size())
                    .equals(second.subList(0, length))) {
                return length;
            }
        }
        return 0;
    }
}
