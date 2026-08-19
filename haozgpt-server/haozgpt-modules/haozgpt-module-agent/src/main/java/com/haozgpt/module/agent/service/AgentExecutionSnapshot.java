package com.haozgpt.module.agent.service;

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
        Set<Long> toolIds) {

    /**
     * 固化工作流和能力集合，避免调用方继续修改当前执行数据。
     */
    public AgentExecutionSnapshot {
        workflow = workflow.deepCopy();
        knowledgeBaseIds = Set.copyOf(knowledgeBaseIds);
        toolIds = Set.copyOf(toolIds);
    }
}
