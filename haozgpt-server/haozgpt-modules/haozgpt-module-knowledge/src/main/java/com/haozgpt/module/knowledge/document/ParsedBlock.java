package com.haozgpt.module.knowledge.document;

/**
 * 文档解析后的结构化块。
 *
 * @param content 块正文
 * @param headingPath 标题路径
 * @param pageNumber 原始页码
 * @param blockType 块类型
 */
public record ParsedBlock(
        String content,
        String headingPath,
        Integer pageNumber,
        BlockType blockType) {

    /**
     * 规范化解析块的可选元数据。
     */
    public ParsedBlock {
        content = content == null ? "" : content.strip();
        headingPath = headingPath == null ? "" : headingPath.strip();
        blockType = blockType == null ? BlockType.PARAGRAPH : blockType;
        if (pageNumber != null && pageNumber <= 0) {
            throw new IllegalArgumentException("文档页码必须大于 0");
        }
    }
}
