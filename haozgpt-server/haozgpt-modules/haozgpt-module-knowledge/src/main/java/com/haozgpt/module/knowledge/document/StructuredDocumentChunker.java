package com.haozgpt.module.knowledge.document;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class StructuredDocumentChunker {

    private static final int DEFAULT_TARGET_TOKENS = 600;
    private static final int DEFAULT_HARD_LIMIT_TOKENS = 800;
    private static final int DEFAULT_OVERLAP_TOKENS = 80;

    private final Cl100kTokenCounter tokenCounter;
    private final int targetTokens;
    private final int hardLimitTokens;
    private final int overlapTokens;

    /**
     * 使用首版固定分片参数创建分片器。
     *
     * @param tokenCounter cl100k_base Token 计数器
     */
    @Autowired
    public StructuredDocumentChunker(Cl100kTokenCounter tokenCounter) {
        this(
                tokenCounter,
                DEFAULT_TARGET_TOKENS,
                DEFAULT_HARD_LIMIT_TOKENS,
                DEFAULT_OVERLAP_TOKENS);
    }

    /**
     * 创建便于边界测试的分片器。
     *
     * @param tokenCounter Token 计数器
     * @param targetTokens 目标 Token 数
     * @param hardLimitTokens 硬上限 Token 数
     * @param overlapTokens 普通文本重叠 Token 数
     */
    StructuredDocumentChunker(
            Cl100kTokenCounter tokenCounter,
            int targetTokens,
            int hardLimitTokens,
            int overlapTokens) {
        this.tokenCounter = tokenCounter;
        this.targetTokens = targetTokens;
        this.hardLimitTokens = hardLimitTokens;
        this.overlapTokens = overlapTokens;
    }

    /**
     * 将抽取文本按标题、段落、表格和代码块边界分片。
     *
     * @param text 抽取后的文档文本
     * @param markdown 是否按 Markdown 结构识别
     * @return 有序分片
     */
    public List<DocumentChunk> chunk(String text, boolean markdown) {
        List<StructuralBlock> blocks = markdown
                ? markdownBlocks(normalize(text))
                : plainTextBlocks(normalize(text));
        List<PendingChunk> pendingChunks = new ArrayList<>();
        for (StructuralBlock block : blocks) {
            splitBlock(block).forEach(part -> appendPart(pendingChunks, part));
        }
        List<DocumentChunk> chunks = new ArrayList<>(pendingChunks.size());
        for (int index = 0; index < pendingChunks.size(); index++) {
            PendingChunk pending = pendingChunks.get(index);
            chunks.add(new DocumentChunk(
                    index,
                    pending.headingPath(),
                    pending.content(),
                    tokenCounter.count(pending.content())));
        }
        return chunks;
    }

    /**
     * 规范化换行并处理空文本。
     *
     * @param text 原始文本
     * @return 统一换行文本
     */
    private String normalize(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    /**
     * 将纯文本按空行形成普通段落块。
     *
     * @param text 纯文本
     * @return 结构块
     */
    private List<StructuralBlock> plainTextBlocks(String text) {
        if (text.isBlank()) {
            return List.of();
        }
        return Arrays.stream(text.split("\\n\\s*\\n"))
                .map(String::strip)
                .filter(value -> !value.isBlank())
                .map(value -> new StructuralBlock("", value, false))
                .toList();
    }

    /**
     * 解析 Markdown 标题、围栏代码、表格和普通段落。
     *
     * @param text Markdown 文本
     * @return 结构块
     */
    private List<StructuralBlock> markdownBlocks(String text) {
        List<StructuralBlock> blocks = new ArrayList<>();
        List<String> headingLevels = new ArrayList<>();
        List<String> currentLines = new ArrayList<>();
        String currentPath = "";
        boolean fencedCode = false;
        boolean table = false;

        for (String line : text.split("\n", -1)) {
            String trimmed = line.strip();
            if (!fencedCode && trimmed.matches("^#{1,6}\\s+.+$")) {
                flushBlock(blocks, currentLines, currentPath, table);
                table = false;
                int level = trimmed.indexOf(' ');
                while (headingLevels.size() >= level) {
                    headingLevels.removeLast();
                }
                while (headingLevels.size() < level - 1) {
                    headingLevels.add("");
                }
                headingLevels.add(trimmed.substring(level + 1).strip());
                currentPath = headingLevels.stream()
                        .filter(value -> !value.isBlank())
                        .reduce((left, right) -> left + " / " + right)
                        .orElse("");
                continue;
            }

            if (trimmed.startsWith("```")) {
                if (!fencedCode && !currentLines.isEmpty()) {
                    flushBlock(blocks, currentLines, currentPath, table);
                    table = false;
                }
                currentLines.add(line);
                fencedCode = !fencedCode;
                if (!fencedCode) {
                    flushBlock(blocks, currentLines, currentPath, true);
                }
                continue;
            }

            if (fencedCode) {
                currentLines.add(line);
                continue;
            }

            boolean lineIsTable = trimmed.startsWith("|") && trimmed.endsWith("|");
            if (!currentLines.isEmpty() && table != lineIsTable) {
                flushBlock(blocks, currentLines, currentPath, table);
            }
            table = lineIsTable;
            if (trimmed.isBlank()) {
                flushBlock(blocks, currentLines, currentPath, table);
                table = false;
            } else {
                currentLines.add(line);
            }
        }
        flushBlock(blocks, currentLines, currentPath, table || fencedCode);
        return blocks;
    }

    /**
     * 将当前行集合写为一个结构块。
     *
     * @param blocks 输出块集合
     * @param lines 当前行
     * @param headingPath 标题路径
     * @param preserveStructure 是否优先保持块结构
     */
    private void flushBlock(
            List<StructuralBlock> blocks,
            List<String> lines,
            String headingPath,
            boolean preserveStructure) {
        if (lines.isEmpty()) {
            return;
        }
        String content = String.join("\n", lines).strip();
        if (!content.isBlank()) {
            blocks.add(new StructuralBlock(headingPath, content, preserveStructure));
        }
        lines.clear();
    }

    /**
     * 把超出硬上限的结构块拆成安全片段。
     *
     * @param block 原始结构块
     * @return 不超过硬上限的片段
     */
    private List<StructuralBlock> splitBlock(StructuralBlock block) {
        if (tokenCounter.count(block.content()) <= hardLimitTokens) {
            return List.of(block);
        }
        if (!block.preserveStructure()) {
            return splitByTokens(block, true);
        }

        List<StructuralBlock> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : block.content().split("\n", -1)) {
            if (tokenCounter.count(line) > hardLimitTokens) {
                flushLinePart(parts, current, block);
                parts.addAll(splitByTokens(
                        new StructuralBlock(block.headingPath(), line, true),
                        false));
                continue;
            }
            String candidate = current.isEmpty() ? line : current + "\n" + line;
            if (!current.isEmpty() && tokenCounter.count(candidate) > hardLimitTokens) {
                flushLinePart(parts, current, block);
            }
            if (!current.isEmpty()) {
                current.append('\n');
            }
            current.append(line);
        }
        flushLinePart(parts, current, block);
        return parts;
    }

    /**
     * 将累积的结构行写入拆分结果。
     *
     * @param parts 输出片段
     * @param current 当前行缓冲
     * @param source 原始块
     */
    private void flushLinePart(
            List<StructuralBlock> parts,
            StringBuilder current,
            StructuralBlock source) {
        if (current.isEmpty()) {
            return;
        }
        parts.add(new StructuralBlock(
                source.headingPath(),
                current.toString(),
                true));
        current.setLength(0);
    }

    /**
     * 按 Token 窗口拆分文本，普通文本保留有限重叠。
     *
     * @param block 原始块
     * @param overlap 是否保留重叠
     * @return Token 窗口片段
     */
    private List<StructuralBlock> splitByTokens(StructuralBlock block, boolean overlap) {
        List<Integer> tokens = tokenCounter.encode(block.content());
        List<StructuralBlock> parts = new ArrayList<>();
        int step = hardLimitTokens - (overlap ? overlapTokens : 0);
        for (int start = 0; start < tokens.size(); start += step) {
            int end = Math.min(start + hardLimitTokens, tokens.size());
            String content = tokenCounter.decode(tokens.subList(start, end));
            if (!content.isBlank()) {
                parts.add(new StructuralBlock(
                        block.headingPath(),
                        content,
                        block.preserveStructure()));
            }
            if (end == tokens.size()) {
                break;
            }
        }
        return parts;
    }

    /**
     * 将普通短块合并至目标长度，结构块保持独立。
     *
     * @param chunks 当前待输出分片
     * @param part 新片段
     */
    private void appendPart(List<PendingChunk> chunks, StructuralBlock part) {
        if (part.preserveStructure() || chunks.isEmpty()) {
            chunks.add(new PendingChunk(part.headingPath(), part.content(), part.preserveStructure()));
            return;
        }
        PendingChunk previous = chunks.getLast();
        String candidate = previous.content() + "\n\n" + part.content();
        if (!previous.preserveStructure()
                && previous.headingPath().equals(part.headingPath())
                && tokenCounter.count(candidate) <= targetTokens) {
            chunks.set(
                    chunks.size() - 1,
                    new PendingChunk(part.headingPath(), candidate, false));
        } else {
            chunks.add(new PendingChunk(part.headingPath(), part.content(), false));
        }
    }

    private record StructuralBlock(
            String headingPath,
            String content,
            boolean preserveStructure) {
    }

    private record PendingChunk(
            String headingPath,
            String content,
            boolean preserveStructure) {
    }
}
