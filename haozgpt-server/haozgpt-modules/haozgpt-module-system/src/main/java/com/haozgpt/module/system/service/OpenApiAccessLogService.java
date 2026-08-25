package com.haozgpt.module.system.service;

import com.haozgpt.module.system.repository.OpenApiAccessLogRepository;
import com.haozgpt.module.system.repository.OpenApiAccessLogRepository.AccessLogQuery;
import com.haozgpt.module.system.repository.OpenApiAccessLogRepository.AccessLogRecord;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class OpenApiAccessLogService {

    private static final int MAX_ERROR_SUMMARY_LENGTH = 512;
    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)Bearer\\s+[^\\s,;]+");
    private static final Pattern SECRET_KEY_PATTERN =
            Pattern.compile("(?i)\\bsk-[A-Za-z0-9_-]{8,}\\b");
    private static final Pattern ASSIGNMENT_PATTERN = Pattern.compile(
            "(?i)(api[_-]?key|authorization|cookie|credential|"
                    + "password|secret|token)"
                    + "(\\s*[:=]\\s*)[^\\s,;]+");

    private final OpenApiAccessLogRepository repository;

    /**
     * 创建开放访问日志服务。
     *
     * @param repository 开放访问日志仓储
     */
    public OpenApiAccessLogService(
            OpenApiAccessLogRepository repository) {
        this.repository = repository;
    }

    /**
     * 分页查询开放访问日志。
     *
     * @param page 页码
     * @param size 每页数量
     * @param requestId 可选请求标识
     * @param traceId 可选 Trace 标识
     * @param apiKeyId 可选平台 Key 主键
     * @param pathTemplate 可选接口路径模板
     * @param responseStatus 可选响应状态
     * @return 访问日志分页
     */
    public AccessLogPage list(
            int page,
            int size,
            String requestId,
            String traceId,
            Long apiKeyId,
            String pathTemplate,
            Integer responseStatus) {
        if (page < 1 || size < 1 || size > 100) {
            throw invalid("分页参数无效");
        }
        if (apiKeyId != null && apiKeyId <= 0) {
            throw invalid("API Key 主键必须为正整数");
        }
        if (responseStatus != null
                && (responseStatus < 100
                        || responseStatus > 599)) {
            throw invalid("响应状态码无效");
        }
        AccessLogQuery query = new AccessLogQuery(
                page,
                size,
                optional(requestId, 64, "Request ID"),
                optional(traceId, 64, "Trace ID"),
                apiKeyId,
                optional(pathTemplate, 300, "接口路径"),
                responseStatus);
        var result = repository.findPage(query);
        return new AccessLogPage(
                page,
                size,
                result.total(),
                result.total() == 0
                        ? 0
                        : (result.total() + size - 1) / size,
                result.items().stream()
                        .map(this::toView)
                        .toList());
    }

    /**
     * 保存一次开放 API 请求完成事实。
     *
     * @param command 请求完成事实
     */
    public void recordOpenApi(OpenApiAccessCommand command) {
        if (command == null
                || command.requestId() == null
                || command.requestId().isBlank()) {
            return;
        }
        Integer responseStatus = command.responseStatus();
        String riskLevel = responseStatus != null
                        && (responseStatus == 401
                                || responseStatus == 403
                                || responseStatus == 429)
                ? "HIGH"
                : responseStatus != null && responseStatus >= 400
                        ? "MEDIUM"
                        : "LOW";
        repository.save(new AccessLogRecord(
                null,
                "OPEN_API",
                command.apiKeyId(),
                null,
                null,
                null,
                null,
                null,
                limited(command.requestId(), 64),
                limited(
                        command.traceId() == null
                                ? command.requestId()
                                : command.traceId(),
                        64),
                null,
                limited(command.idempotencyKey(), 128),
                null,
                limited(command.httpMethod(), 8),
                limited(command.pathTemplate(), 300),
                responseStatus,
                riskLevel,
                command.durationMs() == null
                        ? null
                        : Math.max(0L, command.durationMs()),
                limited(command.errorType(), 64),
                sanitize(command.errorSummary()),
                null,
                OffsetDateTime.now(ZoneOffset.UTC)));
    }

    /**
     * 把日志记录转换为管理视图。
     *
     * @param record 日志记录
     * @return 访问日志视图
     */
    private AccessLogView toView(AccessLogRecord record) {
        return new AccessLogView(
                record.id(),
                record.accessType(),
                record.apiKeyId(),
                record.channelId(),
                record.agentId(),
                record.knowledgeBaseId(),
                record.conversationId(),
                record.runId(),
                record.requestId(),
                record.traceId(),
                record.httpMethod(),
                record.pathTemplate(),
                record.responseStatus(),
                record.riskLevel(),
                record.durationMs(),
                record.errorType(),
                record.errorSummary(),
                record.createdAt());
    }

    /**
     * 规范化可选筛选文本。
     *
     * @param value 原始文本
     * @param maxLength 最大长度
     * @param fieldName 字段说明
     * @return 可选文本
     */
    private String optional(
            String value,
            int maxLength,
            String fieldName) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        if (normalized.length() > maxLength) {
            throw invalid(fieldName + "过长");
        }
        return normalized;
    }

    /**
     * 脱敏并限制错误摘要长度。
     *
     * @param value 原始错误摘要
     * @return 安全错误摘要
     */
    private String sanitize(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String sanitized = BEARER_PATTERN.matcher(value)
                .replaceAll("Bearer ***");
        sanitized = SECRET_KEY_PATTERN.matcher(sanitized)
                .replaceAll("***");
        sanitized = ASSIGNMENT_PATTERN.matcher(sanitized)
                .replaceAll("$1$2***");
        return limited(sanitized, MAX_ERROR_SUMMARY_LENGTH);
    }

    /**
     * 截断超过数据库字段上限的文本。
     *
     * @param value 原始文本
     * @param maxLength 最大长度
     * @return 截断文本
     */
    private String limited(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength
                ? value
                : value.substring(0, maxLength);
    }

    /**
     * 创建查询参数错误。
     *
     * @param detail 错误说明
     * @return 参数错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "open-api-access-log-invalid",
                "开放访问日志查询无效",
                detail);
    }

    public record OpenApiAccessCommand(
            Long apiKeyId,
            String requestId,
            String traceId,
            String idempotencyKey,
            String httpMethod,
            String pathTemplate,
            Integer responseStatus,
            Long durationMs,
            String errorType,
            String errorSummary) {
    }

    public record AccessLogPage(
            int page,
            int size,
            long total,
            long totalPages,
            List<AccessLogView> items) {
    }

    public record AccessLogView(
            Long id,
            String accessType,
            Long apiKeyId,
            Long channelId,
            Long agentId,
            Long knowledgeBaseId,
            Long conversationId,
            Long runId,
            String requestId,
            String traceId,
            String httpMethod,
            String pathTemplate,
            Integer responseStatus,
            String riskLevel,
            Long durationMs,
            String errorType,
            String errorSummary,
            OffsetDateTime createdAt) {
    }
}
