package com.haozgpt.module.system.api;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;

public interface OpenApiAuthorizationApi {

    String REQUEST_CONTEXT_ATTRIBUTE =
            OpenApiAuthorizationApi.class.getName() + ".requestContext";

    /**
     * 独立校验开放 API Bearer Key、IP 和额度。
     *
     * @param authorization Authorization 请求头
     * @param clientIp 客户端 IP
     * @return 开放 API 请求上下文
     */
    OpenApiRequestContext authenticateAndConsume(
            String authorization,
            String clientIp);

    /**
     * 校验当前开放请求的 Scope 和资源范围。
     *
     * @param request HTTP 请求
     * @param requiredScope 要求的 Scope
     * @param resourceType 资源类型
     * @param resourceId 资源主键，无资源约束时为空
     * @return 开放 API 请求上下文
     */
    OpenApiRequestContext authorize(
            HttpServletRequest request,
            OpenApiScope requiredScope,
            OpenApiResourceType resourceType,
            Long resourceId);

    enum OpenApiScope {
        KNOWLEDGE_READ,
        KNOWLEDGE_WRITE,
        KNOWLEDGE_SEARCH,
        KNOWLEDGE_CHAT,
        AGENT_CHAT,
        CONVERSATION_READ,
        TOOL_CONFIRM,
        FEEDBACK_WRITE,
        WEBHOOK_READ
    }

    enum OpenApiResourceType {
        NONE,
        AGENT,
        KNOWLEDGE_BASE
    }

    public record OpenApiRequestContext(
            long apiKeyId,
            String keyPrefix,
            Set<OpenApiScope> scopes,
            Set<Long> agentIds,
            Set<Long> knowledgeBaseIds,
            Long legacyAgentTokenId) {

        /**
         * 固化集合，避免跨模块调用方修改认证结果。
         */
        public OpenApiRequestContext {
            scopes = Set.copyOf(scopes);
            agentIds = Set.copyOf(agentIds);
            knowledgeBaseIds = Set.copyOf(knowledgeBaseIds);
        }

        /**
         * 判断当前 Key 是否允许访问指定资源，空集合表示不限制。
         *
         * @param resourceType 资源类型
         * @param resourceId 资源主键
         * @return 是否允许访问
         */
        public boolean allowsResource(
                OpenApiResourceType resourceType,
                long resourceId) {
            return switch (resourceType) {
                case NONE -> true;
                case AGENT -> agentIds.isEmpty()
                        || agentIds.contains(resourceId);
                case KNOWLEDGE_BASE -> knowledgeBaseIds.isEmpty()
                        || knowledgeBaseIds.contains(resourceId);
            };
        }
    }
}
