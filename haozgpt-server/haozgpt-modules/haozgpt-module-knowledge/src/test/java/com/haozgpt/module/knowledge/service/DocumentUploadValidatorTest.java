package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.web.error.HaozGptProblemException;
import org.junit.jupiter.api.Test;

class DocumentUploadValidatorTest {

    private final DocumentUploadValidator validator = new DocumentUploadValidator();

    /**
     * 验证四种文档格式的扩展名和 MIME 组合可以通过。
     */
    @Test
    void acceptsSupportedExtensionAndMimePairs() {
        assertThatCode(() -> validator.validate("guide.md", "text/markdown", 12))
                .doesNotThrowAnyException();
        assertThatCode(() -> validator.validate("notes.txt", "text/plain", 12))
                .doesNotThrowAnyException();
        assertThatCode(() -> validator.validate("manual.pdf", "application/pdf", 12))
                .doesNotThrowAnyException();
        assertThatCode(() -> validator.validate(
                        "brief.docx",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        12))
                .doesNotThrowAnyException();
    }

    /**
     * 验证扩展名和 MIME 不一致时在写入对象存储前拒绝。
     */
    @Test
    void rejectsMismatchedExtensionAndMime() {
        assertThatThrownBy(() -> validator.validate("manual.pdf", "text/plain", 12))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessage("文件扩展名与内容类型不匹配");
    }

    /**
     * 验证空文件和超过二十 MiB 的文件会被拒绝。
     */
    @Test
    void rejectsEmptyAndOversizedFiles() {
        assertThatThrownBy(() -> validator.validate("notes.txt", "text/plain", 0))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessage("文件不能为空");
        assertThatThrownBy(() -> validator.validate(
                        "notes.txt",
                        "text/plain",
                        20L * 1024 * 1024 + 1))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessage("单个文件不能超过 20 MiB");
    }

    /**
     * 验证双扩展名和可执行文件不会被误判为支持格式。
     */
    @Test
    void rejectsExecutableAndUnsupportedNames() {
        assertThatThrownBy(() -> validator.validate(
                        "notes.txt.exe",
                        "application/octet-stream",
                        12))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessage("仅支持 MD、TXT、PDF 和 DOCX 文件");
    }
}
