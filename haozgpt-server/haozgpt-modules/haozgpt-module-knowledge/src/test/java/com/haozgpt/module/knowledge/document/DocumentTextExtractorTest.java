package com.haozgpt.module.knowledge.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

class DocumentTextExtractorTest {

    private final DocumentTextExtractor extractor = new DocumentTextExtractor();

    /**
     * 验证 Markdown 和纯文本按 UTF-8 保留可读结构。
     */
    @Test
    void extractsMarkdownAndPlainText() {
        String markdown = "# 标题\n\n正文\n\n```java\nreturn true;\n```";
        ParsedDocument markdownDocument = extractor.extract(
                        "guide.md",
                        "text/markdown",
                        new ByteArrayInputStream(markdown.getBytes(StandardCharsets.UTF_8)));
        assertThat(markdownDocument.blocks())
                .extracting(ParsedBlock::content)
                .containsExactly("正文", "```java\nreturn true;\n```");
        assertThat(markdownDocument.blocks().getFirst().headingPath())
                .isEqualTo("标题");

        String text = "第一段\n\n第二段";
        ParsedDocument textDocument = extractor.extract(
                        "notes.txt",
                        "text/plain",
                        new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        assertThat(textDocument.blocks())
                .extracting(ParsedBlock::content)
                .containsExactly("第一段", "第二段");
    }

    /**
     * 验证 PDF 文本可以抽取。
     */
    @Test
    void extractsPdfText() throws Exception {
        byte[] pdf;
        try (PDDocument document = new PDDocument()) {
            PDPage firstPage = new PDPage();
            document.addPage(firstPage);
            try (PDPageContentStream content = new PDPageContentStream(document, firstPage)) {
                content.beginText();
                content.setFont(new PDType1Font(FontName.HELVETICA), 12);
                content.newLineAtOffset(40, 700);
                content.showText("HaozGPT PDF page one");
                content.endText();
            }
            PDPage secondPage = new PDPage();
            document.addPage(secondPage);
            try (PDPageContentStream content = new PDPageContentStream(document, secondPage)) {
                content.beginText();
                content.setFont(new PDType1Font(FontName.HELVETICA), 12);
                content.newLineAtOffset(40, 700);
                content.showText("HaozGPT PDF page two");
                content.endText();
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            pdf = output.toByteArray();
        }

        ParsedDocument document = extractor.extract(
                "manual.pdf",
                "application/pdf",
                new ByteArrayInputStream(pdf));
        assertThat(document.blocks())
                .extracting(ParsedBlock::pageNumber)
                .containsExactly(1, 2);
        assertThat(document.blocks())
                .extracting(ParsedBlock::content)
                .allSatisfy(content -> assertThat(content).startsWith("HaozGPT PDF page"));
        try (PDDocument ignored = Loader.loadPDF(pdf)) {
            assertThat(ignored.getNumberOfPages()).isEqualTo(2);
        }
    }

    /**
     * 验证 DOCX 段落和表格文本可以抽取。
     */
    @Test
    void extractsDocxText() throws Exception {
        byte[] docx;
        try (XWPFDocument document = new XWPFDocument()) {
            document.createParagraph().createRun().setText("HaozGPT DOCX");
            var table = document.createTable(1, 2);
            table.getRow(0).getCell(0).setText("字段");
            table.getRow(0).getCell(1).setText("说明");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.write(output);
            docx = output.toByteArray();
        }

        ParsedDocument document = extractor.extract(
                        "brief.docx",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        new ByteArrayInputStream(docx));
        assertThat(document.blocks())
                .extracting(ParsedBlock::content)
                .contains("HaozGPT DOCX", "| 字段 | 说明 |");
    }

    /**
     * 验证损坏的二进制文档返回稳定解析错误。
     */
    @Test
    void rejectsBrokenBinaryDocument() {
        assertThatThrownBy(() -> extractor.extract(
                        "manual.pdf",
                        "application/pdf",
                        new ByteArrayInputStream(new byte[] {1, 2, 3})))
                .isInstanceOf(DocumentParsingException.class)
                .hasMessage("文档内容无法解析");
    }
}
