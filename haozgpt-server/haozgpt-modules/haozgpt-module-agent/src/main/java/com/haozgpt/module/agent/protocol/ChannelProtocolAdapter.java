package com.haozgpt.module.agent.protocol;

import java.time.Instant;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * 官方渠道协议的编译期适配端口。
 */
public interface ChannelProtocolAdapter {

    /**
     * 返回适配的渠道类型。
     *
     * @return 渠道类型
     */
    String channelType();

    /**
     * 校验版本化非敏感配置和解密后的密钥。
     *
     * @param context 协议配置
     */
    void validateConfiguration(ChannelProtocolContext context);

    /**
     * 校验平台首次绑定时的挑战请求。
     *
     * @param request 回调请求
     * @param context 协议配置
     * @return 应原样返回给平台的挑战文本
     */
    String verifyChallenge(
            ChannelProtocolRequest request,
            ChannelProtocolContext context);

    /**
     * 验签、解密并转换一条官方渠道消息。
     *
     * @param request 回调请求
     * @param context 协议配置
     * @return 统一渠道消息
     */
    ChannelInboundMessage receive(
            ChannelProtocolRequest request,
            ChannelProtocolContext context);

    /**
     * 将 Agent 最终回答发送到官方渠道。
     *
     * @param context 协议配置
     * @param deliveryContext 加密保存后重新解密的事件级路由
     * @param content 最终回答
     * @return 投递结果
     */
    ChannelDeliveryResult sendReply(
            ChannelProtocolContext context,
            JsonNode deliveryContext,
            String content);

    /**
     * 渠道版本化配置。
     *
     * @param schemaVersion 配置结构版本
     * @param config 非敏感配置
     * @param secret 解密后的渠道密钥
     */
    record ChannelProtocolContext(
            int schemaVersion,
            JsonNode config,
            String secret) {
    }

    /**
     * 不依赖 Servlet 的协议请求。
     *
     * @param queryParameters 查询参数
     * @param headers 小写请求头
     * @param body 原始正文
     * @param receivedAt 服务端接收时间
     */
    record ChannelProtocolRequest(
            Map<String, String> queryParameters,
            Map<String, String> headers,
            String body,
            Instant receivedAt) {
    }

    /**
     * 统一渠道消息。
     *
     * @param externalEventId 外部事件唯一标识
     * @param externalSubjectId 外部主体标识
     * @param externalConversationId 外部会话标识
     * @param subjectDisplayName 主体展示名
     * @param content 文本内容
     * @param acknowledgment 回调立即响应文本
     * @param deliveryContext 回复所需事件级路由
     */
    record ChannelInboundMessage(
            String externalEventId,
            String externalSubjectId,
            String externalConversationId,
            String subjectDisplayName,
            String content,
            String acknowledgment,
            JsonNode deliveryContext) {
    }

    /**
     * 官方回复投递结果。
     *
     * @param httpStatus HTTP 状态码
     */
    record ChannelDeliveryResult(int httpStatus) {
    }
}
