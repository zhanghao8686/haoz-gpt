package com.haozgpt.vector.core.exception;

import java.util.Objects;

public final class VectorStoreException extends RuntimeException {

    private final VectorStoreErrorCode code;

    /**
     * 创建不暴露底层数据库细节的向量存储异常。
     *
     * @param code 稳定错误码
     */
    public VectorStoreException(VectorStoreErrorCode code) {
        super(message(code));
        this.code = Objects.requireNonNull(code, "向量存储错误码不能为空");
    }

    /**
     * 创建保留底层原因但不暴露其消息的向量存储异常。
     *
     * @param code 稳定错误码
     * @param cause 底层异常
     */
    public VectorStoreException(VectorStoreErrorCode code, Throwable cause) {
        super(message(code), cause);
        this.code = Objects.requireNonNull(code, "向量存储错误码不能为空");
    }

    /**
     * 返回调用方可稳定判断的错误码。
     *
     * @return 向量存储错误码
     */
    public VectorStoreErrorCode code() {
        return code;
    }

    /**
     * 返回不包含数据库语句和连接信息的固定说明。
     *
     * @param code 稳定错误码
     * @return 脱敏错误说明
     */
    private static String message(VectorStoreErrorCode code) {
        return switch (Objects.requireNonNull(code, "向量存储错误码不能为空")) {
            case INVALID_REQUEST -> "向量存储请求无效";
            case UNAVAILABLE -> "向量存储服务不可用";
        };
    }
}
