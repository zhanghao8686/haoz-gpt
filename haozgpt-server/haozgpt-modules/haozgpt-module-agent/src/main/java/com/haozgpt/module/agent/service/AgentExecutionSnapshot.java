package com.haozgpt.module.agent.service;

import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

public record AgentExecutionSnapshot(
        long agentId,
        String agentName,
        String description,
        long modelConfigId,
        String systemPrompt,
        long workflowVersion,
        int schemaVersion,
        JsonNode workflow,
        String skillPrompt,
        Set<Long> knowledgeBaseIds,
        Set<Long> toolIds,
        String agentType,
        long definitionVersion,
        ConversationExperience conversationExperience) {

    /**
     * 固化工作流和能力集合，避免调用方继续修改当前执行数据。
     */
    public AgentExecutionSnapshot {
        agentType = agentType == null || agentType.isBlank()
                ? AgentType.WORKFLOW.name()
                : agentType;
        definitionVersion = definitionVersion > 0
                ? definitionVersion
                : workflowVersion;
        workflow = workflow.deepCopy();
        skillPrompt = skillPrompt == null ? "" : skillPrompt;
        knowledgeBaseIds = Set.copyOf(knowledgeBaseIds);
        toolIds = Set.copyOf(toolIds);
        conversationExperience = conversationExperience == null
                ? ConversationExperience.empty()
                : conversationExperience;
    }

    /**
     * 兼容旧代码和旧发布快照构造方式，默认按工作流 Agent 处理。
     *
     * @param agentId Agent 主键
     * @param agentName Agent 名称
     * @param description Agent 说明
     * @param modelConfigId 模型主键
     * @param systemPrompt 系统提示词
     * @param workflowVersion 兼容工作流版本
     * @param schemaVersion 执行计划结构版本
     * @param workflow 执行计划
     * @param skillPrompt 技能提示词
     * @param knowledgeBaseIds 技能知识库
     * @param toolIds 授权工具
     */
    public AgentExecutionSnapshot(
            long agentId,
            String agentName,
            String description,
            long modelConfigId,
            String systemPrompt,
            long workflowVersion,
            int schemaVersion,
            JsonNode workflow,
            String skillPrompt,
            Set<Long> knowledgeBaseIds,
            Set<Long> toolIds) {
        this(
                agentId,
                agentName,
                description,
                modelConfigId,
                systemPrompt,
                workflowVersion,
                schemaVersion,
                workflow,
                skillPrompt,
                knowledgeBaseIds,
                toolIds,
                AgentType.WORKFLOW.name(),
                workflowVersion,
                ConversationExperience.empty());
    }

    /**
     * 对话 Agent 的展示配置。
     *
     * @param openingMessage 开场白
     * @param suggestedQuestions 预设问题
     */
    public record ConversationExperience(
            String openingMessage,
            List<String> suggestedQuestions) {

        /**
         * 固化预设问题集合。
         */
        public ConversationExperience {
            suggestedQuestions = suggestedQuestions == null
                    ? List.of()
                    : List.copyOf(suggestedQuestions);
        }

        /**
         * 创建没有开场内容的兼容配置。
         *
         * @return 空展示配置
         */
        public static ConversationExperience empty() {
            return new ConversationExperience(null, List.of());
        }
    }
}
