package com.haozgpt.module.knowledge.document;

import java.util.ArrayList;
import java.util.List;

/**
 * 按标题、段落和结构块边界进行分片。
 */
public class ParagraphChunkingStrategy implements DocumentChunkingStrategy {

    private final Cl100kTokenCounter tokenCounter;

    /**
     * 创建段落分片策略。
     *
     * @param tokenCounter Token 计数器
     */
    public ParagraphChunkingStrategy(Cl100kTokenCounter tokenCounter) {
        this.tokenCounter = tokenCounter;
    }

    /**
     * 保留结构块，并将同一标题下的短段落合并。
     *
     * @param document 结构化文档
     * @param request 分片请求
     * @return 有序分片
     */
    @Override
    public List<DocumentChunk> chunk(
            ParsedDocument document,
            DocumentChunkingRequest request) {
        requireStrategy(request, ChunkStrategy.PARAGRAPH);
        List<DocumentChunkingSupport.ChunkPiece> pieces = new ArrayList<>();
        for (ParsedBlock block : document.blocks()) {
            if (block.content().isBlank()) {
                continue;
            }
            if (tokenCounter.count(block.content()) > request.maxTokens()) {
                pieces.addAll(DocumentChunkingSupport.splitByTokens(
                        block,
                        tokenCounter,
                        request.maxTokens(),
                        request.overlapTokens()));
                continue;
            }
            if (block.blockType() != BlockType.PARAGRAPH || pieces.isEmpty()) {
                pieces.add(new DocumentChunkingSupport.ChunkPiece(
                        block.headingPath(),
                        block.pageNumber(),
                        block.content(),
                        block.blockType()));
                continue;
            }
            DocumentChunkingSupport.ChunkPiece previous = pieces.getLast();
            if (DocumentChunkingSupport.sameSource(previous, block)
                    && tokenCounter.count(previous.content() + "\n\n" + block.content())
                    <= request.maxTokens()) {
                pieces.set(
                        pieces.size() - 1,
                        DocumentChunkingSupport.merge(previous, block));
            } else {
                pieces.add(new DocumentChunkingSupport.ChunkPiece(
                        block.headingPath(),
                        block.pageNumber(),
                        block.content(),
                        block.blockType()));
            }
        }
        return DocumentChunkingSupport.materialize(pieces, tokenCounter);
    }

    /**
     * 校验策略类型。
     *
     * @param request 分片请求
     * @param expected 期望策略
     */
    private void requireStrategy(DocumentChunkingRequest request, ChunkStrategy expected) {
        if (request.chunkStrategy() != expected) {
            throw new IllegalArgumentException("段落策略收到不匹配的分片请求");
        }
    }
}
