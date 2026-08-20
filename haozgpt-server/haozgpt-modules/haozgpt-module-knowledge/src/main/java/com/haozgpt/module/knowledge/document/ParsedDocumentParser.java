package com.haozgpt.module.knowledge.document;

import java.util.ArrayList;
import java.util.List;

/**
 * 将普通文本和 Markdown 转换为结构化文档块。
 */
final class ParsedDocumentParser {

    private ParsedDocumentParser() {
    }

    /**
     * 按空行解析普通文本。
     *
     * @param text 原文
     * @return 结构化文档
     */
    static ParsedDocument plainText(String text) {
        return plainText(text, null);
    }

    /**
     * 按空行解析带来源页码的文本。
     *
     * @param text 原文
     * @param pageNumber 来源页码
     * @return 结构化文档
     */
    static ParsedDocument plainText(String text, Integer pageNumber) {
        String normalized = normalize(text);
        if (normalized.isBlank()) {
            return new ParsedDocument(List.of());
        }
        BlockType blockType = pageNumber == null ? BlockType.PARAGRAPH : BlockType.PAGE;
        List<ParsedBlock> blocks = new ArrayList<>();
        for (String value : normalized.split("\\n\\s*\\n")) {
            if (!value.isBlank()) {
                blocks.add(new ParsedBlock(value, "", pageNumber, blockType));
            }
        }
        return new ParsedDocument(blocks);
    }

    /**
     * 解析 Markdown 标题、代码块、表格和普通段落。
     *
     * @param text Markdown 原文
     * @return 结构化文档
     */
    static ParsedDocument markdown(String text) {
        String normalized = normalize(text);
        if (normalized.isBlank()) {
            return new ParsedDocument(List.of());
        }
        List<ParsedBlock> blocks = new ArrayList<>();
        List<String> headingLevels = new ArrayList<>();
        List<String> currentLines = new ArrayList<>();
        String headingPath = "";
        BlockType currentType = BlockType.PARAGRAPH;
        boolean fencedCode = false;
        boolean table = false;

        for (String line : normalized.split("\n", -1)) {
            String trimmed = line.strip();
            if (!fencedCode && isHeading(trimmed)) {
                addBlock(blocks, currentLines, headingPath, currentType);
                currentType = BlockType.PARAGRAPH;
                int level = headingLevel(trimmed);
                while (headingLevels.size() >= level) {
                    headingLevels.removeLast();
                }
                while (headingLevels.size() < level - 1) {
                    headingLevels.add("");
                }
                headingLevels.add(trimmed.substring(level).strip());
                headingPath = String.join(
                        " / ",
                        headingLevels.stream()
                                .filter(value -> !value.isBlank())
                                .toList());
                continue;
            }

            if (trimmed.startsWith("```")) {
                if (!fencedCode) {
                    addBlock(blocks, currentLines, headingPath, currentType);
                    currentType = BlockType.CODE;
                    fencedCode = true;
                    currentLines.add(line);
                } else {
                    currentLines.add(line);
                    addBlock(blocks, currentLines, headingPath, BlockType.CODE);
                    currentType = BlockType.PARAGRAPH;
                    fencedCode = false;
                }
                continue;
            }

            if (fencedCode) {
                currentLines.add(line);
                continue;
            }

            boolean lineIsTable = isTableLine(trimmed);
            if (!currentLines.isEmpty() && table != lineIsTable) {
                addBlock(blocks, currentLines, headingPath, currentType);
                currentType = BlockType.PARAGRAPH;
            }
            table = lineIsTable;
            if (trimmed.isBlank()) {
                addBlock(blocks, currentLines, headingPath, currentType);
                currentType = BlockType.PARAGRAPH;
                table = false;
            } else {
                currentType = lineIsTable ? BlockType.TABLE : BlockType.PARAGRAPH;
                currentLines.add(line);
            }
        }
        addBlock(
                blocks,
                currentLines,
                headingPath,
                fencedCode ? BlockType.CODE : currentType);
        return new ParsedDocument(blocks);
    }

    /**
     * 规范化换行符。
     *
     * @param text 原文
     * @return 规范化文本
     */
    private static String normalize(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    /**
     * 判断 Markdown 标题。
     *
     * @param line 当前行
     * @return 是否为标题
     */
    private static boolean isHeading(String line) {
        return line.matches("^#{1,6}\\s+.+$");
    }

    /**
     * 读取 Markdown 标题级别。
     *
     * @param line 标题行
     * @return 标题级别
     */
    private static int headingLevel(String line) {
        int index = 0;
        while (index < line.length() && line.charAt(index) == '#') {
            index++;
        }
        return index;
    }

    /**
     * 判断 Markdown 表格行。
     *
     * @param line 当前行
     * @return 是否为表格行
     */
    private static boolean isTableLine(String line) {
        return line.startsWith("|") && line.endsWith("|");
    }

    /**
     * 将当前行写入结构化块。
     *
     * @param blocks 结果集合
     * @param lines 当前行
     * @param headingPath 标题路径
     * @param blockType 块类型
     */
    private static void addBlock(
            List<ParsedBlock> blocks,
            List<String> lines,
            String headingPath,
            BlockType blockType) {
        if (lines.isEmpty()) {
            return;
        }
        String content = String.join("\n", lines).strip();
        lines.clear();
        if (!content.isBlank()) {
            blocks.add(new ParsedBlock(content, headingPath, null, blockType));
        }
    }
}
