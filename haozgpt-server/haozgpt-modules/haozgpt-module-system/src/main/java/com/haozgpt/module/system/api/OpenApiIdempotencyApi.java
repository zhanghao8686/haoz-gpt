package com.haozgpt.module.system.api;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import java.time.OffsetDateTime;
import java.util.Map;

public interface OpenApiIdempotencyApi {

    /**
     * 领取或重放一个开放写请求的幂等记录。
     *
     * @param context 已认证请求上下文
     * @param endpointCode 稳定接口编码
     * @param idempotencyKey 调用方幂等键
     * @param requestBody 规范化请求对象
     * @param expiresAt 幂等记录过期时间
     * @return 幂等决定
     */
    IdempotencyDecision begin(
            OpenApiRequestContext context,
            String endpointCode,
            String idempotencyKey,
            Object requestBody,
            OffsetDateTime expiresAt);

    /**
     * 保存可重放的成功结果。
     *
     * @param recordId 幂等记录主键
     * @param resourceType 结果资源类型
     * @param resourceId 结果资源标识
     * @param responseStatus HTTP 响应状态
     * @param responseSummary 非敏感响应摘要
     */
    void complete(
            long recordId,
            String resourceType,
            String resourceId,
            int responseStatus,
            Map<String, ?> responseSummary);

    /**
     * 保存可重放的失败结果。
     *
     * @param recordId 幂等记录主键
     * @param responseStatus HTTP 响应状态
     * @param responseSummary 非敏感响应摘要
     */
    void fail(
            long recordId,
            int responseStatus,
            Map<String, ?> responseSummary);

    public record IdempotencyDecision(
            long recordId,
            boolean replay,
            Integer responseStatus,
            Map<String, Object> responseSummary) {

        /**
         * 固化响应摘要，避免调用方修改重放结果。
         */
        public IdempotencyDecision {
            responseSummary = responseSummary == null
                    ? Map.of()
                    : Map.copyOf(responseSummary);
        }
    }
}
