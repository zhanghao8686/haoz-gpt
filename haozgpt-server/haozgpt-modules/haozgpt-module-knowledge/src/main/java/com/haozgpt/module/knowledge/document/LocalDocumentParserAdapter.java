package com.haozgpt.module.knowledge.document;

import java.io.IOException;
import java.io.InputStream;
import org.springframework.stereotype.Component;

/**
 * 复用项目现有文本抽取器的本地文档适配器。
 */
@Component
public class LocalDocumentParserAdapter implements DocumentParserAdapter {

    private final DocumentTextExtractor textExtractor;

    /**
     * 创建本地文档解析适配器。
     *
     * @param textExtractor 文档文本抽取器
     */
    public LocalDocumentParserAdapter(DocumentTextExtractor textExtractor) {
        this.textExtractor = textExtractor;
    }

    /**
     * 返回本地解析器类型。
     *
     * @return LOCAL
     */
    @Override
    public String parserType() {
        return "LOCAL";
    }

    /**
     * 返回本地解析器编码。
     *
     * @return LOCAL
     */
    @Override
    public String providerCode() {
        return "LOCAL";
    }

    /**
     * 使用现有 PDF、DOCX、Markdown 和文本抽取器解析。
     *
     * @param request 解析请求
     * @return 结构化文档
     */
    @Override
    public ParsedDocument parse(DocumentParseRequest request) {
        try (InputStream inputStream = request.source().open()) {
            return textExtractor.extract(
                    request.source().fileName(),
                    request.source().contentType(),
                    inputStream);
        } catch (IOException exception) {
            throw new DocumentParsingException(exception);
        }
    }
}
