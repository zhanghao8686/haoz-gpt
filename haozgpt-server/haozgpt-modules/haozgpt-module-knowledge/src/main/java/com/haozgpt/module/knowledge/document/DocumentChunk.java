package com.haozgpt.module.knowledge.document;

public record DocumentChunk(
        int position,
        String headingPath,
        String content,
        int tokenCount) {
}
