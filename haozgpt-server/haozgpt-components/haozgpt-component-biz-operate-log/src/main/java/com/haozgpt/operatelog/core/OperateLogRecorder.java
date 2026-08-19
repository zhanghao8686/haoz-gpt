package com.haozgpt.operatelog.core;

import cn.dev33.satoken.stp.StpUtil;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

public final class OperateLogRecorder {

    private static final String REQUEST_ID_MDC_KEY = "requestId";
    private static final Set<String> SENSITIVE_KEY_PARTS = Set.of(
            "apikey",
            "authorization",
            "cookie",
            "credential",
            "password",
            "secret",
            "token");

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    /**
     * 创建同步操作日志记录器。
     *
     * @param jdbcClient JDBC 客户端
     * @param objectMapper JSON 编解码器
     */
    public OperateLogRecorder(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 在当前事务中记录成功的管理操作。
     *
     * @param operation 操作名称
     * @param targetType 目标类型
     * @param targetId 目标主键
     * @param detail 已筛选的业务详情
     */
    public void recordSuccess(
            String operation,
            String targetType,
            Object targetId,
            Map<String, ?> detail) {
        jdbcClient.sql(
                        """
                        INSERT INTO sys_audit_log (
                            operator_user_id, operation, target_type, target_id,
                            result, request_id, detail
                        )
                        VALUES (
                            :operatorUserId, :operation, :targetType, :targetId,
                            'SUCCESS', :requestId, CAST(:detail AS JSONB)
                        )
                        """)
                .param("operatorUserId", currentOperatorUserId())
                .param("operation", operation)
                .param("targetType", targetType)
                .param("targetId", targetId == null ? null : targetId.toString())
                .param("requestId", MDC.get(REQUEST_ID_MDC_KEY))
                .param("detail", writeDetail(detail))
                .update();
    }

    /**
     * 读取当前 Sa-Token 登录用户。
     *
     * @return 当前用户主键，未登录时为空
     */
    private Long currentOperatorUserId() {
        Object loginId = StpUtil.getLoginIdDefaultNull();
        return loginId == null ? null : Long.valueOf(loginId.toString());
    }

    /**
     * 序列化已脱敏的审计详情。
     *
     * @param detail 原始详情
     * @return JSON 文本
     */
    private String writeDetail(Map<String, ?> detail) {
        try {
            return objectMapper.writeValueAsString(sanitizeDetail(detail));
        } catch (JacksonException exception) {
            throw new IllegalStateException("操作审计详情无法保存", exception);
        }
    }

    /**
     * 递归移除审计详情中的敏感字段。
     *
     * @param detail 原始详情
     * @return 已脱敏详情
     */
    static Map<String, Object> sanitizeDetail(Map<String, ?> detail) {
        Map<String, Object> sanitized = new LinkedHashMap<>();
        if (detail == null) {
            return sanitized;
        }
        detail.forEach((key, value) -> {
            if (key != null && !isSensitiveKey(key)) {
                sanitized.put(key, sanitizeValue(value));
            }
        });
        return sanitized;
    }

    /**
     * 递归处理映射和集合值。
     *
     * @param value 原始值
     * @return 已脱敏值
     */
    private static Object sanitizeValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sanitized = new LinkedHashMap<>();
            map.forEach((key, nestedValue) -> {
                if (key != null && !isSensitiveKey(key.toString())) {
                    sanitized.put(key.toString(), sanitizeValue(nestedValue));
                }
            });
            return sanitized;
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> sanitized = new ArrayList<>();
            iterable.forEach(item -> sanitized.add(sanitizeValue(item)));
            return sanitized;
        }
        return value;
    }

    /**
     * 判断字段名是否表示凭证或认证信息。
     *
     * @param key 字段名
     * @return 是否为敏感字段
     */
    private static boolean isSensitiveKey(String key) {
        String normalized = key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return SENSITIVE_KEY_PARTS.stream().anyMatch(normalized::contains);
    }
}
