package com.haozgpt.module.knowledge.document;

import java.util.List;

/**
 * 文档解析结果。
 *
 * @param blocks 按原文顺序排列的结构化块
 */
public record ParsedDocument(List<ParsedBlock> blocks) {

    /**
     * 保持解析顺序并避免外部修改结果。
     */
    public ParsedDocument {
        blocks = blocks == null
                ? List.of()
                : blocks.stream()
                        .filter(block -> block != null && !block.content().isBlank())
                        .toList();
    }

    /**
     * 判断文档是否没有可处理内容。
     *
     * @return 没有内容时返回 true
     */
    public boolean isEmpty() {
        return blocks.isEmpty();
    }
}
