package com.haozgpt.module.agent.protocol;

import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public final class WeChatMiniProgramChannelProtocolAdapter
        extends AbstractWeChatChannelProtocolAdapter {

    /**
     * 创建微信小程序协议适配器。
     *
     * @param objectMapper JSON 编解码器
     * @param httpClient 受限 HTTP 客户端
     */
    public WeChatMiniProgramChannelProtocolAdapter(
            ObjectMapper objectMapper,
            ChannelProtocolHttpClient httpClient) {
        super(objectMapper, httpClient);
    }

    /**
     * 返回微信小程序渠道类型。
     *
     * @return 渠道类型
     */
    @Override
    public String channelType() {
        return "WECHAT_MINI_PROGRAM";
    }
}
