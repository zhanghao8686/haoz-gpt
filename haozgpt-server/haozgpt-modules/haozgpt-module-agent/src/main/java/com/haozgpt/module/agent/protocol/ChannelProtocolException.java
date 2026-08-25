package com.haozgpt.module.agent.protocol;

/**
 * 不包含供应商原始响应和凭证的稳定协议异常。
 */
public final class ChannelProtocolException extends RuntimeException {

    private final String errorType;
    private final Integer httpStatus;
    private final boolean retryable;

    /**
     * 创建协议异常。
     *
     * @param errorType 稳定错误类型
     * @param message 脱敏错误说明
     * @param httpStatus 可选 HTTP 状态码
     * @param retryable 是否允许重试
     */
    public ChannelProtocolException(
            String errorType,
            String message,
            Integer httpStatus,
            boolean retryable) {
        super(message);
        this.errorType = errorType;
        this.httpStatus = httpStatus;
        this.retryable = retryable;
    }

    /**
     * 返回稳定错误类型。
     *
     * @return 错误类型
     */
    public String errorType() {
        return errorType;
    }

    /**
     * 返回可选 HTTP 状态码。
     *
     * @return HTTP 状态码
     */
    public Integer httpStatus() {
        return httpStatus;
    }

    /**
     * 返回是否允许重试。
     *
     * @return 是否可重试
     */
    public boolean retryable() {
        return retryable;
    }
}
