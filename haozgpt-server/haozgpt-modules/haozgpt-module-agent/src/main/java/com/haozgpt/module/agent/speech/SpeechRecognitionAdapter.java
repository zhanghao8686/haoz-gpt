package com.haozgpt.module.agent.speech;

import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;

/**
 * 把音频转换为用户消息文本的编译期适配器。
 */
public interface SpeechRecognitionAdapter {

    /**
     * 返回适配器供应商编码。
     *
     * @return 供应商编码
     */
    String providerCode();

    /**
     * 识别一段受限音频。
     *
     * @param request 识别请求
     * @return 识别结果
     */
    SpeechRecognitionResult recognize(SpeechRecognitionRequest request);

    record SpeechRecognitionRequest(
            String fileName,
            String contentType,
            byte[] audio,
            ExternalServiceRuntimeConfiguration configuration) {
    }

    record SpeechRecognitionResult(
            String transcript,
            Long durationMs) {
    }
}
