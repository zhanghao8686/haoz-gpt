package com.haozgpt.module.knowledge.document;

import java.util.List;

/**
 * 文档分片请求参数。
 *
 * @param chunkStrategy 分片策略
 * @param maxTokens 单个分片最大 Token 数
 * @param overlapTokens 相邻分片重叠 Token 数
 * @param delimiters 指定分隔符，按普通文本匹配
 */
public record DocumentChunkingRequest(
        ChunkStrategy chunkStrategy,
        int maxTokens,
        int overlapTokens,
        List<String> delimiters) {

    /**
     * 校验并规范化分片参数。
     */
    public DocumentChunkingRequest {
        if (chunkStrategy == null) {
            throw new IllegalArgumentException("分片策略不能为空");
        }
        if (maxTokens <= 0) {
            throw new IllegalArgumentException("最大分片 Token 数必须大于 0");
        }
        if (overlapTokens < 0 || overlapTokens >= maxTokens) {
            throw new IllegalArgumentException("分片重叠 Token 数必须大于等于 0 且小于最大 Token 数");
        }
        List<String> normalizedDelimiters = delimiters == null
                ? List.of()
                : delimiters.stream()
                        .filter(value -> value != null && !value.isEmpty())
                        .toList();
        if (chunkStrategy == ChunkStrategy.DELIMITER && normalizedDelimiters.isEmpty()) {
            throw new IllegalArgumentException("指定分隔符策略至少需要一个分隔符");
        }
        delimiters = normalizedDelimiters;
    }

    /**
     * 创建不带分隔符的分片请求。
     *
     * @param chunkStrategy 分片策略
     * @param maxTokens 最大 Token 数
     * @param overlapTokens 重叠 Token 数
     */
    public DocumentChunkingRequest(
            ChunkStrategy chunkStrategy,
            int maxTokens,
            int overlapTokens) {
        this(chunkStrategy, maxTokens, overlapTokens, List.of());
    }

    /**
     * 创建首版段落分片默认参数。
     *
     * @return 段落分片默认参数
     */
    public static DocumentChunkingRequest paragraphDefaults() {
        return new DocumentChunkingRequest(ChunkStrategy.PARAGRAPH, 800, 80, List.of());
    }
}
