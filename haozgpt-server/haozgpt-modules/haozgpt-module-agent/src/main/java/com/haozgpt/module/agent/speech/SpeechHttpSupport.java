package com.haozgpt.module.agent.speech;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 共享语音 HTTP 适配器的有界读取和配置解析。
 */
final class SpeechHttpSupport {

    /**
     * 工具类不允许创建实例。
     */
    private SpeechHttpSupport() {
    }

    /**
     * 拼接基础地址和相对接口路径。
     *
     * @param baseUrl 基础地址
     * @param path 相对路径
     * @return 完整目标地址
     */
    static URI resolveTarget(String baseUrl, String path) {
        URI base = URI.create(baseUrl.endsWith("/") ? baseUrl : baseUrl + "/");
        URI relative = URI.create(path.startsWith("/") ? path.substring(1) : path);
        if (relative.isAbsolute() || relative.getHost() != null) {
            throw new IllegalArgumentException("speech path must be relative");
        }
        return base.resolve(relative);
    }

    /**
     * 读取字符串设置。
     *
     * @param config 配置
     * @param key 设置名
     * @param fallback 默认值
     * @return 字符串设置
     */
    static String stringSetting(
            Map<String, Object> config,
            String key,
            String fallback) {
        Object value = config.get(key);
        return value instanceof String text && !text.isBlank() ? text : fallback;
    }

    /**
     * 读取受上下限保护的整数设置。
     *
     * @param config 配置
     * @param key 设置名
     * @param fallback 默认值
     * @param minimum 最小值
     * @param maximum 最大值
     * @return 整数设置
     */
    static int intSetting(
            Map<String, Object> config,
            String key,
            int fallback,
            int minimum,
            int maximum) {
        Object value = config.get(key);
        if (!(value instanceof Number number)) {
            return fallback;
        }
        int result = number.intValue();
        return Math.max(minimum, Math.min(maximum, result));
    }

    /**
     * 读取规范化的字符串集合设置。
     *
     * @param config 配置
     * @param key 设置名
     * @param fallback 默认值
     * @return 字符串集合
     */
    static Set<String> stringSet(
            Map<String, Object> config,
            String key,
            Set<String> fallback) {
        Object value = config.get(key);
        if (!(value instanceof List<?> values)) {
            return fallback;
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (Object item : values) {
            if (item instanceof String text && !text.isBlank()) {
                result.add(normalizeContentType(text));
            }
        }
        return result.isEmpty() ? fallback : Set.copyOf(result);
    }

    /**
     * 去除媒体类型参数并转换为小写。
     *
     * @param contentType 原始媒体类型
     * @return 基础媒体类型
     */
    static String normalizeContentType(String contentType) {
        if (contentType == null) {
            return "";
        }
        int parameterIndex = contentType.indexOf(';');
        String baseType = parameterIndex < 0
                ? contentType
                : contentType.substring(0, parameterIndex);
        return baseType.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 读取不超过限制的请求或响应正文。
     *
     * @param inputStream 输入流
     * @param maxBytes 最大字节数
     * @return 有界字节
     * @throws IOException 读取失败或超限
     */
    static byte[] readBounded(InputStream inputStream, int maxBytes)
            throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(
                Math.min(maxBytes, 8192));
        byte[] buffer = new byte[8192];
        int total = 0;
        int count;
        while ((count = inputStream.read(buffer)) >= 0) {
            total += count;
            if (total > maxBytes) {
                throw new IOException("body exceeds limit");
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    /**
     * 尽力关闭供应商错误响应。
     *
     * @param inputStream 响应流
     */
    static void closeQuietly(InputStream inputStream) {
        try {
            inputStream.close();
        } catch (IOException ignored) {
            // HTTP 状态是主失败。
        }
    }
}
