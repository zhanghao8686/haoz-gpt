package com.haozgpt.module.knowledge.document;

import java.util.ArrayList;
import java.util.List;

/**
 * 按 Token 窗口和重叠长度进行分片。
 */
public class LengthChunkingStrategy implements DocumentChunkingStrategy {

    private final Cl100kTokenCounter tokenCounter;

    /**
     * 创建长度分片策略。
     *
     * @param tokenCounter Token 计数器
     */
    public LengthChunkingStrategy(Cl100kTokenCounter tokenCounter) {
        this.tokenCounter = tokenCounter;
    }

    /**
     * 对每个解析块执行固定 Token 窗口切分。
     *
     * @param document 结构化文档
     * @param request 分片请求
     * @return 有序分片
     */
    @Override
    public List<DocumentChunk> chunk(
            ParsedDocument document,
            DocumentChunkingRequest request) {
        if (request.chunkStrategy() != ChunkStrategy.LENGTH) {
            throw new IllegalArgumentException("长度策略收到不匹配的分片请求");
        }
        List<DocumentChunkingSupport.ChunkPiece> pieces = new ArrayList<>();
        for (ParsedBlock block : document.blocks()) {
            pieces.addAll(DocumentChunkingSupport.splitByTokens(
                    block,
                    tokenCounter,
                    request.maxTokens(),
                    request.overlapTokens()));
        }
        return DocumentChunkingSupport.materialize(pieces, tokenCounter);
    }
}
