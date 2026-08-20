package com.haozgpt.module.knowledge.document;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 三种分片策略共享的 Token 窗口和结果物化逻辑。
 */
final class DocumentChunkingSupport {

    private DocumentChunkingSupport() {
    }

    /**
     * 将中间分片物化为稳定位置和哈希。
     *
     * @param pieces 中间分片
     * @param tokenCounter Token 计数器
     * @return 正式分片
     */
    static List<DocumentChunk> materialize(
            List<ChunkPiece> pieces,
            Cl100kTokenCounter tokenCounter) {
        List<DocumentChunk> chunks = new ArrayList<>(pieces.size());
        for (int index = 0; index < pieces.size(); index++) {
            ChunkPiece piece = pieces.get(index);
            String content = piece.content().strip();
            chunks.add(new DocumentChunk(
                    index,
                    piece.headingPath(),
                    piece.pageNumber(),
                    content,
                    tokenCounter.count(content),
                    null));
        }
        return chunks;
    }

    /**
     * 按 Token 窗口拆分单个结构块。
     *
     * @param block 结构块
     * @param tokenCounter Token 计数器
     * @param maxTokens 最大 Token 数
     * @param overlapTokens 重叠 Token 数
     * @return 中间分片
     */
    static List<ChunkPiece> splitByTokens(
            ParsedBlock block,
            Cl100kTokenCounter tokenCounter,
            int maxTokens,
            int overlapTokens) {
        List<Integer> tokens = tokenCounter.encode(block.content());
        if (tokens.isEmpty()) {
            return List.of();
        }
        int step = maxTokens - overlapTokens;
        List<ChunkPiece> pieces = new ArrayList<>();
        for (int start = 0; start < tokens.size(); start += step) {
            int end = Math.min(start + maxTokens, tokens.size());
            String content = tokenCounter.decode(tokens.subList(start, end)).strip();
            while (tokenCounter.count(content) > maxTokens && end > start + 1) {
                end--;
                content = tokenCounter.decode(tokens.subList(start, end)).strip();
            }
            if (!content.isBlank()) {
                pieces.add(new ChunkPiece(
                        block.headingPath(),
                        block.pageNumber(),
                        content,
                        block.blockType()));
            }
            if (end == tokens.size()) {
                break;
            }
        }
        return pieces;
    }

    /**
     * 判断两个块是否可以合并。
     *
     * @param left 左块
     * @param right 右块
     * @return 可以合并时返回 true
     */
    static boolean sameSource(ChunkPiece left, ParsedBlock right) {
        return left.blockType() == BlockType.PARAGRAPH
                && right.blockType() == BlockType.PARAGRAPH
                && Objects.equals(left.headingPath(), right.headingPath())
                && Objects.equals(left.pageNumber(), right.pageNumber());
    }

    /**
     * 合并两个普通段落。
     *
     * @param left 左块
     * @param right 右块
     * @return 合并块
     */
    static ChunkPiece merge(ChunkPiece left, ParsedBlock right) {
        return new ChunkPiece(
                right.headingPath(),
                right.pageNumber(),
                left.content() + "\n\n" + right.content(),
                BlockType.PARAGRAPH);
    }

    /**
     * 按字面分隔符切分文本，并保留分隔符。
     *
     * @param block 原始块
     * @param delimiters 分隔符
     * @return 中间分片
     */
    static List<ChunkPiece> splitByDelimiters(
            ParsedBlock block,
            List<String> delimiters) {
        List<ChunkPiece> pieces = new ArrayList<>();
        String text = block.content();
        int cursor = 0;
        while (cursor < text.length()) {
            int matchStart = -1;
            int matchEnd = -1;
            for (String delimiter : delimiters) {
                int candidate = text.indexOf(delimiter, cursor);
                if (candidate >= 0
                        && (matchStart < 0
                        || candidate < matchStart
                        || candidate == matchStart
                        && delimiter.length() > matchEnd - matchStart)) {
                    matchStart = candidate;
                    matchEnd = candidate + delimiter.length();
                }
            }
            if (matchStart < 0) {
                addPiece(pieces, block, text.substring(cursor));
                break;
            }
            addPiece(pieces, block, text.substring(cursor, matchEnd));
            cursor = matchEnd;
        }
        return pieces;
    }

    /**
     * 添加非空中间分片。
     *
     * @param pieces 结果集合
     * @param block 来源块
     * @param content 分片内容
     */
    private static void addPiece(
            List<ChunkPiece> pieces,
            ParsedBlock block,
            String content) {
        if (!content.isBlank()) {
            pieces.add(new ChunkPiece(
                    block.headingPath(),
                    block.pageNumber(),
                    content.strip(),
                    block.blockType()));
        }
    }

    /**
     * 分片策略内部使用的中间结构。
     *
     * @param headingPath 标题路径
     * @param pageNumber 页码
     * @param content 正文
     * @param blockType 块类型
     */
    record ChunkPiece(
            String headingPath,
            Integer pageNumber,
            String content,
            BlockType blockType) {
    }
}
