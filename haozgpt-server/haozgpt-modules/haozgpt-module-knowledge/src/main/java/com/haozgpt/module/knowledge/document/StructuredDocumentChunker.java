package com.haozgpt.module.knowledge.document;

import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 旧文档处理链使用的段落分片兼容入口。
 */
@Component
public class StructuredDocumentChunker {

    private static final int DEFAULT_HARD_LIMIT_TOKENS = 800;
    private static final int DEFAULT_OVERLAP_TOKENS = 80;

    private final DocumentChunkingService chunkingService;
    private final int hardLimitTokens;
    private final int overlapTokens;

    /**
     * 创建首版默认段落分片器。
     *
     * @param tokenCounter Token 计数器
     */
    @Autowired
    public StructuredDocumentChunker(Cl100kTokenCounter tokenCounter) {
        this(tokenCounter, 600, DEFAULT_HARD_LIMIT_TOKENS, DEFAULT_OVERLAP_TOKENS);
    }

    /**
     * 创建便于兼容测试的分片器。
     *
     * @param tokenCounter Token 计数器
     * @param targetTokens 旧版目标 Token 数，保留兼容参数
     * @param hardLimitTokens 最大 Token 数
     * @param overlapTokens 重叠 Token 数
     */
    StructuredDocumentChunker(
            Cl100kTokenCounter tokenCounter,
            int targetTokens,
            int hardLimitTokens,
            int overlapTokens) {
        if (targetTokens <= 0) {
            throw new IllegalArgumentException("目标 Token 数必须大于 0");
        }
        this.chunkingService = new DocumentChunkingService(tokenCounter);
        this.hardLimitTokens = hardLimitTokens;
        this.overlapTokens = overlapTokens;
    }

    /**
     * 对结构化文档执行段落分片。
     *
     * @param document 结构化文档
     * @return 有序分片
     */
    public List<DocumentChunk> chunk(ParsedDocument document) {
        return chunkingService.chunk(
                document,
                new DocumentChunkingRequest(
                        ChunkStrategy.PARAGRAPH,
                        hardLimitTokens,
                        overlapTokens,
                        List.of()));
    }

    /**
     * 保留旧的文本分片调用方式。
     *
     * @param text 抽取文本
     * @param markdown 是否 Markdown
     * @return 有序分片
     */
    public List<DocumentChunk> chunk(String text, boolean markdown) {
        ParsedDocument document = markdown
                ? ParsedDocumentParser.markdown(text)
                : ParsedDocumentParser.plainText(text);
        return chunk(document);
    }
}
