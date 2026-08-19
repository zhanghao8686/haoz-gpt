package com.haozgpt.module.knowledge.document;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.stereotype.Component;

@Component
public class DocumentTextExtractor {

    /**
     * 按已校验的文档类型抽取可分片文本。
     *
     * @param fileName 原始文件名
     * @param contentType 内容类型
     * @param inputStream 对象读取流
     * @return 抽取后的文本
     */
    public String extract(String fileName, String contentType, InputStream inputStream) {
        String extension = extensionOf(fileName);
        try {
            return switch (extension) {
                case "md", "txt" -> new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
                case "pdf" -> extractPdf(inputStream);
                case "docx" -> extractDocx(inputStream);
                default -> throw new IOException("unsupported document type");
            };
        } catch (IOException | RuntimeException exception) {
            if (exception instanceof DocumentParsingException parsingException) {
                throw parsingException;
            }
            throw new DocumentParsingException(exception);
        }
    }

    /**
     * 从 PDF 读取页面文本。
     *
     * @param inputStream PDF 输入流
     * @return PDF 文本
     */
    private String extractPdf(InputStream inputStream) throws IOException {
        try (RandomAccessReadBuffer buffer = new RandomAccessReadBuffer(inputStream);
                PDDocument document = Loader.loadPDF(buffer)) {
            return new PDFTextStripper().getText(document).strip();
        }
    }

    /**
     * 从 DOCX 读取段落和表格文本。
     *
     * @param inputStream DOCX 输入流
     * @return DOCX 文本
     */
    private String extractDocx(InputStream inputStream) throws IOException {
        try (XWPFDocument document = new XWPFDocument(inputStream);
                XWPFWordExtractor extractor = new XWPFWordExtractor(document)) {
            return extractor.getText().strip();
        }
    }

    /**
     * 读取最后一个文件扩展名。
     *
     * @param fileName 原始文件名
     * @return 小写扩展名
     */
    private String extensionOf(String fileName) {
        String safeName = fileName == null ? "" : fileName;
        int separator = safeName.lastIndexOf('.');
        return separator < 0 ? "" : safeName.substring(separator + 1).toLowerCase(Locale.ROOT);
    }
}
