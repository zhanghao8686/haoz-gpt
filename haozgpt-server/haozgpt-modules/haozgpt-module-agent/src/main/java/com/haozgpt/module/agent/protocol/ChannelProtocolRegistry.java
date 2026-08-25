package com.haozgpt.module.agent.protocol;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public final class ChannelProtocolRegistry {

    private final Map<String, ChannelProtocolAdapter> adapters;

    /**
     * 按渠道类型注册编译期协议适配器。
     *
     * @param adapters 协议适配器
     */
    public ChannelProtocolRegistry(List<ChannelProtocolAdapter> adapters) {
        Map<String, ChannelProtocolAdapter> registered =
                new LinkedHashMap<>();
        for (ChannelProtocolAdapter adapter : adapters) {
            if (registered.put(adapter.channelType(), adapter) != null) {
                throw new IllegalStateException(
                        "官方渠道协议适配器重复: " + adapter.channelType());
            }
        }
        this.adapters = Map.copyOf(registered);
    }

    /**
     * 查询指定渠道类型的协议适配器。
     *
     * @param channelType 渠道类型
     * @return 协议适配器
     */
    public ChannelProtocolAdapter require(String channelType) {
        ChannelProtocolAdapter adapter = adapters.get(channelType);
        if (adapter == null) {
            throw new ChannelProtocolException(
                    "channel-protocol-unsupported",
                    "当前渠道类型没有官方协议适配器",
                    null,
                    false);
        }
        return adapter;
    }
}
