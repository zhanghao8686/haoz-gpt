package com.haozgpt.module.knowledge.document;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 文档分片及其来源元数据。
 *
 * @param position 文档内从 0 开始的分片位置
 * @param headingPath 标题路径
 * @param pageNumber 原始页码
 * @param content 分片正文
 * @param tokenCount 分片 Token 数
 * @param contentHash 分片正文 SHA-256
 */
public record DocumentChunk(
        int position,
        String headingPath,
        Integer pageNumber,
        String content,
        int tokenCount,
        String contentHash) {

    /**
     * 规范化分片内容并补齐稳定哈希。
     */
    public DocumentChunk {
        headingPath = headingPath == null ? "" : headingPath.strip();
        content = content == null ? "" : content.strip();
        if (position < 0) {
            throw new IllegalArgumentException("分片位置不能小于 0");
        }
        if (content.isBlank()) {
            throw new IllegalArgumentException("分片正文不能为空");
        }
        if (tokenCount <= 0) {
            throw new IllegalArgumentException("分片 Token 数必须大于 0");
        }
        if (pageNumber != null && pageNumber <= 0) {
            throw new IllegalArgumentException("分片页码必须大于 0");
        }
        contentHash = contentHash == null || contentHash.isBlank()
                ? sha256(content)
                : contentHash;
    }

    /**
     * 保留旧调用方使用的四参数构造方式。
     *
     * @param position 分片位置
     * @param headingPath 标题路径
     * @param content 分片正文
     * @param tokenCount Token 数
     */
    public DocumentChunk(
            int position,
            String headingPath,
            String content,
            int tokenCount) {
        this(position, headingPath, null, content, tokenCount, null);
    }

    /**
     * 创建带页码但由对象自动计算哈希的分片。
     *
     * @param position 分片位置
     * @param headingPath 标题路径
     * @param pageNumber 原始页码
     * @param content 分片正文
     * @param tokenCount Token 数
     */
    public DocumentChunk(
            int position,
            String headingPath,
            Integer pageNumber,
            String content,
            int tokenCount) {
        this(position, headingPath, pageNumber, content, tokenCount, null);
    }

    /**
     * 仅修改分片位置并保留其余内容。
     *
     * @param newPosition 新位置
     * @return 新分片
     */
    public DocumentChunk withPosition(int newPosition) {
        return new DocumentChunk(
                newPosition,
                headingPath,
                pageNumber,
                content,
                tokenCount,
                contentHash);
    }

    /**
     * 计算正文 SHA-256 哈希。
     *
     * @param value 正文
     * @return 十六进制哈希
     */
    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 算法不可用", exception);
        }
    }
}
