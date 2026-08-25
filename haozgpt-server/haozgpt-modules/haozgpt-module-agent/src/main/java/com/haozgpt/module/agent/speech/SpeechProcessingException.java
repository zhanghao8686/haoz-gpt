package com.haozgpt.module.agent.speech;

/**
 * 表示语音供应商调用或响应处理失败，错误信息保持稳定且不包含供应商原文。
 */
public final class SpeechProcessingException extends RuntimeException {

    /**
     * 创建语音处理异常。
     *
     * @param message 对外稳定错误
     * @param cause 原始异常
     */
    public SpeechProcessingException(String message, Throwable cause) {
        super(message, cause);
    }
}
