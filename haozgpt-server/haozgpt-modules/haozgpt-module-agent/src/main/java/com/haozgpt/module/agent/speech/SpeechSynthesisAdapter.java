package com.haozgpt.module.agent.speech;

import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;

/**
 * 把最终文本回答转换为音频的编译期适配器。
 */
public interface SpeechSynthesisAdapter {

    /**
     * 返回适配器供应商编码。
     *
     * @return 供应商编码
     */
    String providerCode();

    /**
     * 合成一段受限音频。
     *
     * @param request 合成请求
     * @return 合成结果
     */
    SpeechSynthesisResult synthesize(SpeechSynthesisRequest request);

    record SpeechSynthesisRequest(
            String text,
            ExternalServiceRuntimeConfiguration configuration) {
    }

    record SpeechSynthesisResult(
            byte[] audio,
            String contentType,
            Long durationMs) {
    }
}
