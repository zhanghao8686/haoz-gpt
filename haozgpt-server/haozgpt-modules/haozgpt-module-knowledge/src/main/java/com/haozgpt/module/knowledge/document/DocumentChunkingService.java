package com.haozgpt.module.knowledge.document;

import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 文档分片统一入口。
 */
@Component
public class DocumentChunkingService {

    private final ParagraphChunkingStrategy paragraphStrategy;
    private final LengthChunkingStrategy lengthStrategy;
    private final DelimiterChunkingStrategy delimiterStrategy;

    /**
     * 创建统一分片服务。
     *
     * @param tokenCounter Token 计数器
     */
    public DocumentChunkingService(Cl100kTokenCounter tokenCounter) {
        this.paragraphStrategy = new ParagraphChunkingStrategy(tokenCounter);
        this.lengthStrategy = new LengthChunkingStrategy(tokenCounter);
        this.delimiterStrategy = new DelimiterChunkingStrategy(tokenCounter);
    }

    /**
     * 根据请求选择唯一分片策略。
     *
     * @param document 结构化文档
     * @param request 分片请求
     * @return 有序分片
     */
    public List<DocumentChunk> chunk(
            ParsedDocument document,
            DocumentChunkingRequest request) {
        return switch (request.chunkStrategy()) {
            case PARAGRAPH -> paragraphStrategy.chunk(document, request);
            case LENGTH -> lengthStrategy.chunk(document, request);
            case DELIMITER -> delimiterStrategy.chunk(document, request);
        };
    }
}
