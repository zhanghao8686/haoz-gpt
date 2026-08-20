package com.haozgpt.module.knowledge.document;

import java.util.ArrayList;
import java.util.List;

/**
 * 按用户提供的字面分隔符进行分片。
 */
public class DelimiterChunkingStrategy implements DocumentChunkingStrategy {

    private final Cl100kTokenCounter tokenCounter;

    /**
     * 创建指定分隔符分片策略。
     *
     * @param tokenCounter Token 计数器
     */
    public DelimiterChunkingStrategy(Cl100kTokenCounter tokenCounter) {
        this.tokenCounter = tokenCounter;
    }

    /**
     * 按字面分隔符切分，超长片段回退到 Token 窗口。
     *
     * @param document 结构化文档
     * @param request 分片请求
     * @return 有序分片
     */
    @Override
    public List<DocumentChunk> chunk(
            ParsedDocument document,
            DocumentChunkingRequest request) {
        if (request.chunkStrategy() != ChunkStrategy.DELIMITER) {
            throw new IllegalArgumentException("指定分隔符策略收到不匹配的分片请求");
        }
        List<DocumentChunkingSupport.ChunkPiece> pieces = new ArrayList<>();
        for (ParsedBlock block : document.blocks()) {
            for (DocumentChunkingSupport.ChunkPiece piece :
                    DocumentChunkingSupport.splitByDelimiters(block, request.delimiters())) {
                if (tokenCounter.count(piece.content()) <= request.maxTokens()) {
                    pieces.add(piece);
                } else {
                    pieces.addAll(DocumentChunkingSupport.splitByTokens(
                            new ParsedBlock(
                                    piece.content(),
                                    piece.headingPath(),
                                    piece.pageNumber(),
                                    piece.blockType()),
                            tokenCounter,
                            request.maxTokens(),
                            request.overlapTokens()));
                }
            }
        }
        return DocumentChunkingSupport.materialize(pieces, tokenCounter);
    }
}
