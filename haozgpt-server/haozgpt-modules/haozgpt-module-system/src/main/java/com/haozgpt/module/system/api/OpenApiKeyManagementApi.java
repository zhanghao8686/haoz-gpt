package com.haozgpt.module.system.api;

import java.time.Instant;
import java.util.List;

public interface OpenApiKeyManagementApi {

    /**
     * 为旧 Agent Token 管理入口创建最小权限平台 Key。
     *
     * @param agentId Agent 主键
     * @param name Key 名称
     * @return 仅本次包含明文的平台 Key
     */
    CreatedAgentApiKey createAgentChatKey(long agentId, String name);

    /**
     * 查询一个 Agent 对应的平台 Key。
     *
     * @param agentId Agent 主键
     * @return Agent 平台 Key 列表
     */
    List<AgentApiKeyView> listAgentChatKeys(long agentId);

    /**
     * 撤销一个 Agent 对应的平台 Key。
     *
     * @param agentId Agent 主键
     * @param apiKeyId 平台 Key 主键
     */
    void revokeAgentChatKey(long agentId, long apiKeyId);

    public record AgentApiKeyView(
            long id,
            long agentId,
            String name,
            String prefix,
            String status,
            Instant createdAt,
            Instant revokedAt) {
    }

    public record CreatedAgentApiKey(
            long id,
            long agentId,
            String name,
            String prefix,
            String status,
            Instant createdAt,
            String apiKey) {
    }
}
