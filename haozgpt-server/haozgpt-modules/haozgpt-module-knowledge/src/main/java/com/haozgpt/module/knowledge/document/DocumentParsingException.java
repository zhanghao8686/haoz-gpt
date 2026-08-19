package com.haozgpt.module.knowledge.document;

public class DocumentParsingException extends RuntimeException {

    /**
     * 创建不包含原始文档内容的解析错误。
     *
     * @param cause 底层解析异常
     */
    public DocumentParsingException(Throwable cause) {
        super("文档内容无法解析", cause);
    }
}
