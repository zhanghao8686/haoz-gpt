package com.haozgpt.module.knowledge.document;

import java.util.List;

/**
 * 一种文档分片策略。
 */
public interface DocumentChunkingStrategy {

    /**
     * 按请求参数生成文档分片。
     *
     * @param document 结构化文档
     * @param request 分片请求
     * @return 有序分片
     */
    List<DocumentChunk> chunk(ParsedDocument document, DocumentChunkingRequest request);
}
