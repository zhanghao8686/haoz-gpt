package com.haozgpt.module.knowledge.document;

import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import java.io.IOException;
import java.io.InputStream;

/**
 * 将原始对象转换为稳定结构化文档的编译期适配器。
 */
public interface DocumentParserAdapter {

    /**
     * 返回解析器类型。
     *
     * @return LOCAL 或 MINERU
     */
    String parserType();

    /**
     * 返回供应商适配器编码。
     *
     * @return 编译期适配器编码
     */
    String providerCode();

    /**
     * 解析一份原始文档。
     *
     * @param request 解析请求
     * @return 结构化文档
     */
    ParsedDocument parse(DocumentParseRequest request);

    /**
     * 文档解析请求。
     *
     * @param source 原始文档来源
     * @param configuration 可选外部服务运行配置
     */
    record DocumentParseRequest(
            DocumentSource source,
            ExternalServiceRuntimeConfiguration configuration) {
    }

    /**
     * 可重复打开的原始文档来源。
     *
     * @param fileName 文件名
     * @param contentType 内容类型
     * @param contentSize 内容大小
     * @param inputStreamSupplier 对象读取流提供器
     */
    record DocumentSource(
            String fileName,
            String contentType,
            long contentSize,
            InputStreamSupplier inputStreamSupplier) {

        /**
         * 为一次解析打开新的对象读取流。
         *
         * @return 对象读取流
         * @throws IOException 对象无法读取
         */
        public InputStream open() throws IOException {
            return inputStreamSupplier.open();
        }
    }

    @FunctionalInterface
    interface InputStreamSupplier {

        /**
         * 打开新的对象读取流。
         *
         * @return 对象读取流
         * @throws IOException 对象无法读取
         */
        InputStream open() throws IOException;
    }
}
