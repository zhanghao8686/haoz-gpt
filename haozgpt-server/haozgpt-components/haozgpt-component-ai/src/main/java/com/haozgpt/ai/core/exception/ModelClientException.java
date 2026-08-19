package com.haozgpt.ai.core.exception;

import java.util.Objects;

public final class ModelClientException extends RuntimeException {

    private final ModelClientErrorCode code;

    /**
     * 创建不携带外部敏感详情的稳定模型异常。
     *
     * @param code 稳定错误码
     */
    public ModelClientException(ModelClientErrorCode code) {
        super(message(code));
        this.code = Objects.requireNonNull(code, "模型错误码不能为空");
    }

    /**
     * 返回稳定错误码。
     *
     * @return 稳定错误码
     */
    public ModelClientErrorCode code() {
        return code;
    }

    /**
     * 返回不包含外部响应和凭证的固定错误说明。
     *
     * @param code 稳定错误码
     * @return 固定错误说明
     */
    private static String message(ModelClientErrorCode code) {
        return switch (Objects.requireNonNull(code, "模型错误码不能为空")) {
            case CAPABILITY_UNSUPPORTED -> "模型能力不受支持";
            case PROVIDER_UNAVAILABLE -> "模型服务不可用";
            case HTTP_ERROR -> "模型服务返回错误";
            case TIMEOUT -> "模型请求超时";
            case INVALID_RESPONSE -> "模型服务响应无效";
        };
    }
}
