package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.service.ConversationAgentDraftService.ConversationAgentDraftView;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 将对话 Agent 草稿转换为统一执行器可运行的标准计划。
 */
@Component
public class ConversationExecutionPlanFactory {

    private final ObjectMapper objectMapper;

    /**
     * 创建对话执行计划工厂。
     *
     * @param objectMapper JSON 编解码器
     */
    public ConversationExecutionPlanFactory(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 根据对话草稿生成稳定节点和连线的执行计划。
     *
     * @param draft 已校验的对话草稿
     * @return 标准执行计划
     */
    public JsonNode create(ConversationAgentDraftView draft) {
        ObjectNode workflow = objectMapper.createObjectNode().put("schemaVersion", 1);
        ArrayNode nodes = workflow.putArray("nodes");
        ArrayNode edges = workflow.putArray("edges");

        ObjectNode startConfig = objectMapper.createObjectNode();
        startConfig.putArray("inputVariables");
        nodes.add(node(
                "conversation-start",
                "START",
                "接收问题",
                startConfig));
        String previousNodeId = "conversation-start";
        if (!draft.knowledgeBaseIds().isEmpty()) {
            ObjectNode knowledgeConfig = objectMapper.createObjectNode()
                    .put("retrievalMode", draft.retrievalMode())
                    .put("citationTokenBudget", draft.citationTokenBudget())
                    .put("queryOptimization", draft.queryOptimization())
                    .put("sortStrategy", draft.sortStrategy());
            ArrayNode knowledgeBaseIds = knowledgeConfig.putArray("knowledgeBaseIds");
            draft.knowledgeBaseIds().forEach(knowledgeBaseIds::add);
            if (draft.topK() != null) {
                knowledgeConfig.put("topK", draft.topK());
            }
            if (draft.minimumRelevance() != null) {
                knowledgeConfig.put("minimumRelevance", draft.minimumRelevance());
            }
            if (draft.rerankModelConfigId() != null) {
                knowledgeConfig.put("rerankModelConfigId", draft.rerankModelConfigId());
            }
            ArrayNode bindings = knowledgeConfig.putArray("knowledgeBindings");
            draft.knowledgeBindings().forEach(binding -> {
                ObjectNode bindingNode = bindings.addObject()
                        .put("knowledgeBaseId", binding.knowledgeBaseId())
                        .put("enabled", binding.enabled())
                        .put("weight", binding.weight())
                        .put("priority", binding.priority());
                bindingNode.set("filterExpression", binding.filterExpression());
            });
            nodes.add(node(
                    "conversation-knowledge",
                    "KNOWLEDGE",
                    "知识检索",
                    knowledgeConfig));
            edges.add(edge(
                    "conversation-start-to-knowledge",
                    previousNodeId,
                    "conversation-knowledge"));
            previousNodeId = "conversation-knowledge";
        }

        nodes.add(node(
                "conversation-llm",
                "LLM",
                "生成回答",
                objectMapper.createObjectNode()
                        .put("modelConfigId", draft.modelConfigId())
                        .put("prompt", "")
                        .put("temperature", draft.temperature())
                        .put("stream", true)));
        edges.add(edge(
                previousNodeId + "-to-llm",
                previousNodeId,
                "conversation-llm"));
        nodes.add(node(
                "conversation-end",
                "END",
                "回复用户",
                objectMapper.createObjectNode()
                        .put("outputTemplate", "{{conversation-llm.output}}")));
        edges.add(edge(
                "conversation-llm-to-end",
                "conversation-llm",
                "conversation-end"));
        return workflow;
    }

    /**
     * 创建标准节点。
     *
     * @param id 节点 ID
     * @param type 节点类型
     * @param name 节点名称
     * @param config 节点配置
     * @return 节点 JSON
     */
    private ObjectNode node(
            String id,
            String type,
            String name,
            ObjectNode config) {
        ObjectNode node = objectMapper.createObjectNode()
                .put("id", id)
                .put("type", type)
                .put("name", name);
        node.set("config", config);
        return node;
    }

    /**
     * 创建标准节点连线。
     *
     * @param id 连线 ID
     * @param sourceNodeId 来源节点
     * @param targetNodeId 目标节点
     * @return 连线 JSON
     */
    private ObjectNode edge(
            String id,
            String sourceNodeId,
            String targetNodeId) {
        return objectMapper.createObjectNode()
                .put("id", id)
                .put("sourceNodeId", sourceNodeId)
                .put("sourcePort", "output")
                .put("targetNodeId", targetNodeId)
                .put("targetPort", "input");
    }
}
