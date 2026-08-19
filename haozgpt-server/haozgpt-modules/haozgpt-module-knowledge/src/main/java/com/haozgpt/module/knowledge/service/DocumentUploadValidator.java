package com.haozgpt.module.knowledge.service;

import com.haozgpt.web.error.HaozGptProblemException;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class DocumentUploadValidator {

    public static final long MAX_FILE_SIZE = 20L * 1024 * 1024;

    private static final Map<String, String> SUPPORTED_TYPES = Map.of(
            "md", "text/markdown",
            "txt", "text/plain",
            "pdf", "application/pdf",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    /**
     * 在对象写入前校验文件名、内容类型和大小。
     *
     * @param fileName 原始文件名
     * @param contentType 请求声明的内容类型
     * @param contentLength 文件字节数
     */
    public void validate(String fileName, String contentType, long contentLength) {
        if (contentLength <= 0) {
            throw invalidUpload("文件不能为空");
        }
        if (contentLength > MAX_FILE_SIZE) {
            throw invalidUpload("单个文件不能超过 20 MiB");
        }
        String extension = extensionOf(fileName);
        String expectedType = SUPPORTED_TYPES.get(extension);
        if (expectedType == null) {
            throw invalidUpload("仅支持 MD、TXT、PDF 和 DOCX 文件");
        }
        String normalizedType = contentType == null
                ? ""
                : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (!expectedType.equals(normalizedType)) {
            throw invalidUpload("文件扩展名与内容类型不匹配");
        }
    }

    /**
     * 读取文件名最后一个扩展名。
     *
     * @param fileName 原始文件名
     * @return 小写扩展名
     */
    private String extensionOf(String fileName) {
        String safeName = fileName == null ? "" : fileName.trim();
        int separator = safeName.lastIndexOf('.');
        if (separator <= 0 || separator == safeName.length() - 1) {
            return "";
        }
        return safeName.substring(separator + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * 创建稳定的上传校验错误。
     *
     * @param detail 可直接展示的错误说明
     * @return 上传校验异常
     */
    private HaozGptProblemException invalidUpload(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "invalid-document-upload",
                "文档上传失败",
                detail);
    }
}
