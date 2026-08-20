package com.haozgpt.module.knowledge.document;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

/**
 * 文档结构化解析器。
 */
@Component
public class DocumentTextExtractor {

    /**
     * 按文件类型抽取结构化文档块。
     *
     * @param fileName 原始文件名
     * @param contentType 内容类型
     * @param inputStream 对象读取流
     * @return 结构化解析结果
     */
    public ParsedDocument extract(String fileName, String contentType, InputStream inputStream) {
        String extension = extensionOf(fileName);
        try {
            return switch (extension) {
                case "md" -> ParsedDocumentParser.markdown(
                        new String(inputStream.readAllBytes(), StandardCharsets.UTF_8));
                case "txt" -> ParsedDocumentParser.plainText(
                        new String(inputStream.readAllBytes(), StandardCharsets.UTF_8));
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
     * 按页抽取 PDF 文本并保留原始页码。
     *
     * @param inputStream PDF 输入流
     * @return 结构化 PDF 文档
     */
    private ParsedDocument extractPdf(InputStream inputStream) throws IOException {
        try (RandomAccessReadBuffer buffer = new RandomAccessReadBuffer(inputStream);
                PDDocument document = Loader.loadPDF(buffer)) {
            PDFTextStripper stripper = new PDFTextStripper();
            List<ParsedBlock> blocks = new ArrayList<>();
            for (int pageNumber = 1; pageNumber <= document.getNumberOfPages(); pageNumber++) {
                stripper.setStartPage(pageNumber);
                stripper.setEndPage(pageNumber);
                ParsedDocument page = ParsedDocumentParser.plainText(
                        stripper.getText(document),
                        pageNumber);
                blocks.addAll(page.blocks());
            }
            return new ParsedDocument(blocks);
        }
    }

    /**
     * 按段落和表格边界抽取 DOCX。
     *
     * @param inputStream DOCX 输入流
     * @return 结构化 DOCX 文档
     */
    private ParsedDocument extractDocx(InputStream inputStream) throws IOException {
        try (XWPFDocument document = new XWPFDocument(inputStream)) {
            List<ParsedBlock> blocks = new ArrayList<>();
            for (IBodyElement element : document.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    String content = paragraph.getText();
                    if (content != null && !content.isBlank()) {
                        blocks.add(new ParsedBlock(
                                content,
                                "",
                                null,
                                BlockType.PARAGRAPH));
                    }
                } else if (element instanceof XWPFTable table) {
                    String content = renderTable(table);
                    if (!content.isBlank()) {
                        blocks.add(new ParsedBlock(
                                content,
                                "",
                                null,
                                BlockType.TABLE));
                    }
                }
            }
            return new ParsedDocument(blocks);
        }
    }

    /**
     * 将 DOCX 表格转换为稳定的 Markdown 表格文本。
     *
     * @param table DOCX 表格
     * @return 表格文本
     */
    private String renderTable(XWPFTable table) {
        return table.getRows().stream()
                .map(this::renderTableRow)
                .filter(value -> !value.isBlank())
                .reduce((left, right) -> left + "\n" + right)
                .orElse("");
    }

    /**
     * 将 DOCX 表格行转换为文本。
     *
     * @param row 表格行
     * @return 表格行文本
     */
    private String renderTableRow(XWPFTableRow row) {
        return row.getTableCells().stream()
                .map(cell -> cell.getText().replace("|", "\\|").strip())
                .reduce("|", (line, cell) -> line + " " + cell + " |")
                .strip();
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
