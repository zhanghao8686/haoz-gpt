package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import com.haozgpt.module.system.api.OpenApiIdempotencyApi;
import com.haozgpt.module.system.repository.OpenApiIdempotencyRepository;
import com.haozgpt.module.system.repository.OpenApiIdempotencyRepository.IdempotencyClaim;
import com.haozgpt.module.system.repository.OpenApiIdempotencyRepository.IdempotencyRecord;
import com.haozgpt.web.error.HaozGptProblemException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;

@Service
public class OpenApiIdempotencyService implements OpenApiIdempotencyApi {

    private static final TypeReference<Map<String, Object>> MAP_TYPE =
            new TypeReference<>() {
            };

    private final OpenApiIdempotencyRepository repository;
    private final ObjectMapper objectMapper;

    /**
     * 创建开放请求幂等服务。
     *
     * @param repository 幂等仓储
     * @param objectMapper JSON 编解码器
     */
    public OpenApiIdempotencyService(
            OpenApiIdempotencyRepository repository,
            ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    /**
     * 领取或重放一个开放写请求。
     *
     * @param context 已认证请求上下文
     * @param endpointCode 稳定接口编码
     * @param idempotencyKey 调用方幂等键
     * @param requestBody 请求对象
     * @param expiresAt 幂等记录过期时间
     * @return 幂等决定
     */
    @Override
    public IdempotencyDecision begin(
            OpenApiRequestContext context,
            String endpointCode,
            String idempotencyKey,
            Object requestBody,
            OffsetDateTime expiresAt) {
        validateBegin(context, endpointCode, idempotencyKey, expiresAt);
        String digest = digestRequest(requestBody);
        IdempotencyClaim claim = repository.claim(
                context.apiKeyId(),
                endpointCode.trim(),
                idempotencyKey.trim(),
                digest,
                expiresAt);
        IdempotencyRecord record = claim.record();
        if (!MessageDigest.isEqual(
                record.requestDigest().getBytes(StandardCharsets.US_ASCII),
                digest.getBytes(StandardCharsets.US_ASCII))) {
            throw conflict("同一幂等键不能用于不同请求内容");
        }
        if (claim.acquired()) {
            return new IdempotencyDecision(
                    record.id(), false, null, Map.of());
        }
        if ("PROCESSING".equals(record.status())) {
            throw conflict("相同幂等请求正在处理中");
        }
        return new IdempotencyDecision(
                record.id(),
                true,
                record.responseStatus(),
                readSummary(record.responseSummaryJson()));
    }

    /**
     * 保存可重放成功结果。
     *
     * @param recordId 幂等记录主键
     * @param resourceType 资源类型
     * @param resourceId 资源标识
     * @param responseStatus HTTP 状态
     * @param responseSummary 响应摘要
     */
    @Override
    public void complete(
            long recordId,
            String resourceType,
            String resourceId,
            int responseStatus,
            Map<String, ?> responseSummary) {
        finish(
                recordId,
                "SUCCEEDED",
                resourceType,
                resourceId,
                responseStatus,
                responseSummary);
    }

    /**
     * 保存可重放失败结果。
     *
     * @param recordId 幂等记录主键
     * @param responseStatus HTTP 状态
     * @param responseSummary 响应摘要
     */
    @Override
    public void fail(
            long recordId,
            int responseStatus,
            Map<String, ?> responseSummary) {
        finish(
                recordId,
                "FAILED",
                null,
                null,
                responseStatus,
                responseSummary);
    }

    /**
     * 保存幂等最终结果。
     *
     * @param recordId 幂等记录主键
     * @param status 最终状态
     * @param resourceType 资源类型
     * @param resourceId 资源标识
     * @param responseStatus HTTP 状态
     * @param responseSummary 响应摘要
     */
    private void finish(
            long recordId,
            String status,
            String resourceType,
            String resourceId,
            int responseStatus,
            Map<String, ?> responseSummary) {
        if (recordId <= 0
                || responseStatus < 100
                || responseStatus > 599
                || length(resourceType) > 64
                || length(resourceId) > 128) {
            throw invalid("幂等结果参数无效");
        }
        if (!repository.finish(
                recordId,
                status,
                blankToNull(resourceType),
                blankToNull(resourceId),
                responseStatus,
                writeSummary(responseSummary))) {
            throw conflict("幂等请求已经结束或不存在");
        }
    }

    /**
     * 校验幂等领取参数。
     *
     * @param context 认证上下文
     * @param endpointCode 接口编码
     * @param idempotencyKey 幂等键
     * @param expiresAt 过期时间
     */
    private void validateBegin(
            OpenApiRequestContext context,
            String endpointCode,
            String idempotencyKey,
            OffsetDateTime expiresAt) {
        if (context == null
                || endpointCode == null
                || endpointCode.isBlank()
                || endpointCode.trim().length() > 100
                || idempotencyKey == null
                || idempotencyKey.isBlank()
                || idempotencyKey.trim().length() > 128
                || expiresAt == null
                || !expiresAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC))) {
            throw invalid("幂等键、接口编码或过期时间无效");
        }
    }

    /**
     * 计算稳定请求摘要。
     *
     * @param requestBody 请求对象
     * @return SHA-256 摘要
     */
    private String digestRequest(Object requestBody) {
        try {
            byte[] canonical = objectMapper.writer()
                    .with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsBytes(requestBody);
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", exception);
        } catch (JacksonException exception) {
            throw invalid("幂等请求内容无法生成摘要");
        }
    }

    /**
     * 序列化非敏感响应摘要。
     *
     * @param summary 响应摘要
     * @return JSON 文本
     */
    private String writeSummary(Map<String, ?> summary) {
        try {
            return objectMapper.writeValueAsString(
                    summary == null ? Map.of() : summary);
        } catch (JacksonException exception) {
            throw invalid("幂等响应摘要无法保存");
        }
    }

    /**
     * 读取可重放响应摘要。
     *
     * @param json JSON 文本
     * @return 响应摘要
     */
    private Map<String, Object> readSummary(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return Map.copyOf(objectMapper.readValue(json, MAP_TYPE));
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的幂等响应摘要无效", exception);
        }
    }

    /**
     * 返回文本长度。
     *
     * @param value 文本
     * @return 长度
     */
    private int length(String value) {
        return value == null ? 0 : value.length();
    }

    /**
     * 把空文本转换为空值。
     *
     * @param value 原始文本
     * @return 规范化文本
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 创建幂等参数错误。
     *
     * @param detail 错误说明
     * @return 参数错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "open-api-idempotency-invalid",
                "开放 API 幂等参数无效",
                detail);
    }

    /**
     * 创建幂等冲突错误。
     *
     * @param detail 错误说明
     * @return 冲突错误
     */
    private HaozGptProblemException conflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "open-api-idempotency-conflict",
                "开放 API 幂等冲突",
                detail);
    }
}
