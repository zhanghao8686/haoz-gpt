package com.haozgpt.module.agent.service;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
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
        ConversationExperience conversationExperience,
        AvatarReference avatar,
        GenerationConfiguration generationConfiguration,
        RoutingConfiguration routingConfiguration,
        List<ToolBindingConfiguration> toolBindings) {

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
        Set<Long> resolvedToolIds = new LinkedHashSet<>(
                toolIds == null ? Set.of() : toolIds);
        if (toolBindings == null) {
            int[] order = {0};
            toolBindings = resolvedToolIds.stream()
                    .sorted()
                    .map(toolId -> new ToolBindingConfiguration(
                            toolId,
                            null,
                            "HTTP",
                            "LOW",
                            "NONE",
                            order[0]++))
                    .toList();
        } else {
            toolBindings = List.copyOf(toolBindings);
            toolBindings.stream()
                    .map(ToolBindingConfiguration::toolId)
                    .forEach(resolvedToolIds::add);
        }
        toolIds = Set.copyOf(resolvedToolIds);
        conversationExperience = conversationExperience == null
                ? ConversationExperience.empty()
                : conversationExperience;
        avatar = avatar == null ? AvatarReference.empty() : avatar;
        generationConfiguration = generationConfiguration == null
                ? GenerationConfiguration.defaults()
                : generationConfiguration;
        routingConfiguration = routingConfiguration == null
                ? RoutingConfiguration.defaults()
                : routingConfiguration;
    }

    /**
     * 兼容尚未包含工具绑定快照的完整构造方式。
     *
     * @param agentId Agent 主键
     * @param agentName Agent 名称
     * @param description Agent 说明
     * @param modelConfigId 模型主键
     * @param systemPrompt 系统提示词
     * @param workflowVersion 工作流版本
     * @param schemaVersion 执行计划结构版本
     * @param workflow 执行计划
     * @param skillPrompt 技能提示词
     * @param knowledgeBaseIds 知识库主键
     * @param toolIds 工具主键
     * @param agentType Agent 类型
     * @param definitionVersion 草稿版本
     * @param conversationExperience 对话展示配置
     * @param avatar 头像引用
     * @param generationConfiguration 模型生成配置
     * @param routingConfiguration 意图和兜底配置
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
            Set<Long> toolIds,
            String agentType,
            long definitionVersion,
            ConversationExperience conversationExperience,
            AvatarReference avatar,
            GenerationConfiguration generationConfiguration,
            RoutingConfiguration routingConfiguration) {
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
                agentType,
                definitionVersion,
                conversationExperience,
                avatar,
                generationConfiguration,
                routingConfiguration,
                null);
    }

    /**
     * 兼容尚未包含意图路由的完整快照构造方式。
     *
     * @param agentId Agent 主键
     * @param agentName Agent 名称
     * @param description Agent 说明
     * @param modelConfigId 模型主键
     * @param systemPrompt 系统提示词
     * @param workflowVersion 工作流版本
     * @param schemaVersion 执行计划结构版本
     * @param workflow 执行计划
     * @param skillPrompt 技能提示词
     * @param knowledgeBaseIds 知识库主键
     * @param toolIds 工具主键
     * @param agentType Agent 类型
     * @param definitionVersion 草稿版本
     * @param conversationExperience 对话展示配置
     * @param avatar 头像引用
     * @param generationConfiguration 模型生成配置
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
            Set<Long> toolIds,
            String agentType,
            long definitionVersion,
            ConversationExperience conversationExperience,
            AvatarReference avatar,
            GenerationConfiguration generationConfiguration) {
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
                agentType,
                definitionVersion,
                conversationExperience,
                avatar,
                generationConfiguration,
                RoutingConfiguration.defaults(),
                null);
    }

    /**
     * 兼容旧完整构造方式，新增运行配置使用默认值。
     *
     * @param agentId Agent 主键
     * @param agentName Agent 名称
     * @param description Agent 说明
     * @param modelConfigId 模型主键
     * @param systemPrompt 系统提示词
     * @param workflowVersion 工作流版本
     * @param schemaVersion 执行计划结构版本
     * @param workflow 执行计划
     * @param skillPrompt 技能提示词
     * @param knowledgeBaseIds 知识库主键
     * @param toolIds 工具主键
     * @param agentType Agent 类型
     * @param definitionVersion 草稿版本
     * @param conversationExperience 对话展示配置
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
            Set<Long> toolIds,
            String agentType,
            long definitionVersion,
            ConversationExperience conversationExperience) {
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
                agentType,
                definitionVersion,
                conversationExperience,
                AvatarReference.empty(),
                GenerationConfiguration.defaults(),
                RoutingConfiguration.defaults(),
                null);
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
                ConversationExperience.empty(),
                AvatarReference.empty(),
                GenerationConfiguration.defaults(),
                RoutingConfiguration.defaults(),
                null);
    }

    /**
     * 发布快照中的工具绑定和有效确认策略。
     *
     * @param toolId 工具主键
     * @param toolName 工具名称
     * @param toolType 工具类型
     * @param riskLevel 风险等级
     * @param confirmationPolicy 有效确认策略
     * @param toolOrder 声明顺序
     */
    public record ToolBindingConfiguration(
            long toolId,
            String toolName,
            String toolType,
            String riskLevel,
            String confirmationPolicy,
            int toolOrder) {

        /**
         * 校验快照中的工具绑定字段。
         */
        public ToolBindingConfiguration {
            if (toolId <= 0) {
                throw new IllegalArgumentException("工具主键必须为正数");
            }
            toolType = toolType == null || toolType.isBlank() ? "HTTP" : toolType;
            riskLevel = riskLevel == null || riskLevel.isBlank() ? "LOW" : riskLevel;
            confirmationPolicy = confirmationPolicy == null || confirmationPolicy.isBlank()
                    ? "NONE"
                    : confirmationPolicy;
            if (toolOrder < 0) {
                throw new IllegalArgumentException("工具顺序不能为负数");
            }
        }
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

    /**
     * Agent 头像对象引用。
     *
     * @param storageType 存储类型
     * @param bucket 存储桶
     * @param objectKey 对象键
     */
    public record AvatarReference(
            String storageType,
            String bucket,
            String objectKey) {

        /**
         * 创建没有头像的兼容配置。
         *
         * @return 空头像引用
         */
        public static AvatarReference empty() {
            return new AvatarReference(null, null, null);
        }
    }

    /**
     * Agent 模型生成和上下文配置。
     *
     * @param temperature 模型生成温度
     * @param contextMessageCount 上下文消息数量
     */
    public record GenerationConfiguration(
            BigDecimal temperature,
            int contextMessageCount) {

        /**
         * 校验并规范化运行配置。
         */
        public GenerationConfiguration {
            temperature = temperature == null ? new BigDecimal("0.3") : temperature;
            if (temperature.compareTo(BigDecimal.ZERO) < 0
                    || temperature.compareTo(BigDecimal.valueOf(2)) > 0) {
                throw new IllegalArgumentException("模型温度必须在 0 到 2 之间");
            }
            if (contextMessageCount < 0 || contextMessageCount > 100) {
                throw new IllegalArgumentException("上下文消息数量必须在 0 到 100 之间");
            }
        }

        /**
         * 创建与历史运行行为一致的默认配置。
         *
         * @return 默认运行配置
         */
        public static GenerationConfiguration defaults() {
            return new GenerationConfiguration(new BigDecimal("0.3"), 6);
        }
    }

    /**
     * 对话 Agent 的意图路由和知识未命中配置。
     *
     * @param enabled 是否启用意图路由
     * @param modelConfigId 可选意图识别模型
     * @param fallbackPolicy 知识未命中策略
     * @param fallbackMessage 兜底话术
     * @param routes 发布时固化的路由
     */
    public record RoutingConfiguration(
            boolean enabled,
            Long modelConfigId,
            String fallbackPolicy,
            String fallbackMessage,
            List<IntentRouteDefinition> routes) {

        private static final Set<String> FALLBACK_POLICIES = Set.of(
                "STRICT_KNOWLEDGE",
                "KNOWLEDGE_FIRST",
                "MODEL_FALLBACK");

        /**
         * 固化路由集合并校验兜底策略。
         */
        public RoutingConfiguration {
            fallbackPolicy = fallbackPolicy == null || fallbackPolicy.isBlank()
                    ? "KNOWLEDGE_FIRST"
                    : fallbackPolicy;
            if (!FALLBACK_POLICIES.contains(fallbackPolicy)) {
                throw new IllegalArgumentException("知识未命中兜底策略不受支持");
            }
            routes = routes == null ? List.of() : List.copyOf(routes);
        }

        /**
         * 创建与历史运行行为一致的默认路由配置。
         *
         * @return 默认路由配置
         */
        public static RoutingConfiguration defaults() {
            return new RoutingConfiguration(
                    false,
                    null,
                    "KNOWLEDGE_FIRST",
                    null,
                    List.of());
        }
    }

    /**
     * 发布快照中的单条意图路由。
     *
     * @param id 路由主键
     * @param intentCode 意图编码
     * @param name 意图名称
     * @param description 意图说明
     * @param recognitionMode 识别方式
     * @param recognitionConfig 受限识别配置
     * @param targetType 目标类型
     * @param targetConfig 目标配置
     * @param priority 优先级
     * @param enabled 是否启用
     * @param defaultRoute 是否默认路由
     */
    public record IntentRouteDefinition(
            long id,
            String intentCode,
            String name,
            String description,
            String recognitionMode,
            JsonNode recognitionConfig,
            String targetType,
            JsonNode targetConfig,
            int priority,
            boolean enabled,
            boolean defaultRoute) {

        /**
         * 固化两个 JSON 配置，避免发布快照被调用方修改。
         */
        public IntentRouteDefinition {
            recognitionConfig = recognitionConfig == null
                    ? tools.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                    : recognitionConfig.deepCopy();
            targetConfig = targetConfig == null
                    ? tools.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                    : targetConfig.deepCopy();
        }
    }
}
