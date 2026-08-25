package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.AgentRepository.AgentRecord;
import com.haozgpt.module.agent.repository.AgentRepository.KnowledgeBindingRecord;
import com.haozgpt.module.agent.repository.ConversationAgentRepository;
import com.haozgpt.module.agent.repository.ConversationAgentRepository.ConversationDraftCommand;
import com.haozgpt.module.agent.repository.ConversationAgentRepository.ConversationDraftRecord;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.ConversationExperience;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi.KnowledgeBaseSummary;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.port.ObjectStorage;
import com.haozgpt.web.error.HaozGptProblemException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

/**
 * 对话 Agent 草稿服务。
 */
@Service
public class ConversationAgentDraftService {

    private static final Set<String> RETRIEVAL_MODES = Set.of("SEMANTIC", "KEYWORD", "HYBRID");
    private static final Set<String> SORT_STRATEGIES = Set.of("SCORE", "PRIORITY_WEIGHTED");
    private static final Set<String> FALLBACK_POLICIES = Set.of(
            "STRICT_KNOWLEDGE",
            "KNOWLEDGE_FIRST",
            "MODEL_FALLBACK");
    private static final Set<String> FILTER_FIELDS =
            Set.of("schemaVersion", "documentIds", "fileNames");

    private final AgentRepository agentRepository;
    private final ConversationAgentRepository conversationRepository;
    private final KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi;
    private final ModelRuntimeConfigurationService modelConfigurationService;
    private final ObjectStorage objectStorage;
    private final ObjectMapper objectMapper;
    private final ConversationExecutionPlanFactory executionPlanFactory;
    private final IntentRoutingService intentRoutingService;
    private final ToolSkillService toolSkillService;

    /**
     * 创建对话 Agent 草稿服务。
     *
     * @param agentRepository Agent 公共仓储
     * @param conversationRepository 对话草稿仓储
     * @param knowledgeBaseAvailabilityApi 知识库可用性接口
     * @param modelConfigurationService 模型运行配置服务
     * @param objectStorage 对象存储
     * @param objectMapper JSON 编解码器
     * @param executionPlanFactory 对话执行计划工厂
     * @param intentRoutingService 意图路由服务
     * @param toolSkillService 工具和技能能力服务
     */
    public ConversationAgentDraftService(
            AgentRepository agentRepository,
            ConversationAgentRepository conversationRepository,
            KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi,
            ModelRuntimeConfigurationService modelConfigurationService,
            ObjectStorage objectStorage,
            ObjectMapper objectMapper,
            ConversationExecutionPlanFactory executionPlanFactory,
            IntentRoutingService intentRoutingService,
            ToolSkillService toolSkillService) {
        this.agentRepository = agentRepository;
        this.conversationRepository = conversationRepository;
        this.knowledgeBaseAvailabilityApi = knowledgeBaseAvailabilityApi;
        this.modelConfigurationService = modelConfigurationService;
        this.objectStorage = objectStorage;
        this.objectMapper = objectMapper;
        this.executionPlanFactory = executionPlanFactory;
        this.intentRoutingService = intentRoutingService;
        this.toolSkillService = toolSkillService;
    }

    /**
     * 查询对话 Agent 完整草稿。
     *
     * @param agentId Agent 主键
     * @return 对话 Agent 草稿
     */
    public ConversationAgentDraftView get(long agentId) {
        AgentRecord agent = requireConversationAgent(agentId);
        conversationRepository.createDefaultDraft(agentId);
        ConversationDraftRecord draft = conversationRepository.findDraft(agentId)
                .orElseThrow(() -> invalid("对话 Agent 草稿不存在"));
        return toView(agent, draft, agentRepository.findKnowledgeBindings(agentId));
    }

    /**
     * 保存对话 Agent 公共配置和专属配置。
     *
     * @param agentId Agent 主键
     * @param command 对话 Agent 草稿命令
     * @return 保存后的对话 Agent 草稿
     */
    @Transactional
    public ConversationAgentDraftView update(
            long agentId,
            ConversationAgentDraftCommand command) {
        agentRepository.lockAgent(agentId);
        AgentRecord existing = requireConversationAgent(agentId);
        conversationRepository.createDefaultDraft(agentId);
        ConversationDraftRecord current = conversationRepository.findDraft(agentId)
                .orElseThrow(() -> invalid("对话 Agent 草稿不存在"));
        ValidatedCommand validated = validate(command, current);
        try {
            agentRepository.updateAgent(new AgentRecord(
                    existing.id(),
                    validated.name(),
                    validated.description(),
                    existing.status(),
                    existing.agentType(),
                    existing.enabled(),
                    validated.avatar().storageType(),
                    validated.avatar().bucket(),
                    validated.avatar().objectKey(),
                    validated.modelConfigId(),
                    validated.systemPrompt(),
                    existing.draftVersion(),
                    existing.updatedAt()));
            agentRepository.replaceKnowledgeBindings(agentId, validated.knowledgeBindings());
            conversationRepository.updateDraft(new ConversationDraftCommand(
                    agentId,
                    validated.openingMessage(),
                    validated.suggestedQuestionsJson(),
                    validated.retrievalMode(),
                    validated.minimumRelevance(),
                    validated.citationTokenBudget(),
                    validated.rerankModelConfigId(),
                    validated.queryOptimization(),
                    validated.temperature(),
                    validated.contextMessageCount(),
                    validated.topK(),
                    validated.sortStrategy(),
                    validated.intentRoutingEnabled(),
                    validated.intentModelConfigId(),
                    validated.fallbackPolicy(),
                    validated.fallbackMessage()));
        } catch (DataIntegrityViolationException exception) {
            throw invalid("Agent 名称或引用已存在");
        }
        return get(agentId);
    }

    /**
     * 准备不落工作流草稿的对话 Agent 执行快照。
     *
     * @param agentId Agent 主键
     * @return 可执行快照
     */
    public AgentExecutionSnapshot prepareDraftRun(long agentId) {
        ConversationAgentDraftView draft = get(agentId);
        ToolSkillService.SkillRuntimeCapabilities skillCapabilities =
                toolSkillService.resolveBoundSkillCapabilities(agentId);
        Set<Long> knowledgeBaseIds = new LinkedHashSet<>(draft.knowledgeBaseIds());
        knowledgeBaseIds.addAll(skillCapabilities.knowledgeBaseIds());
        List<AgentExecutionSnapshot.ToolBindingConfiguration> toolBindings =
                toolSkillService.resolveExecutionToolBindings(
                        agentId,
                        skillCapabilities.toolIds());
        Set<Long> toolIds = toolBindings.stream()
                .map(AgentExecutionSnapshot.ToolBindingConfiguration::toolId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return new AgentExecutionSnapshot(
                draft.id(),
                draft.name(),
                draft.description(),
                draft.modelConfigId(),
                draft.systemPrompt(),
                draft.draftVersion(),
                1,
                executionPlanFactory.create(draft),
                skillCapabilities.prompt(),
                Set.copyOf(knowledgeBaseIds),
                toolIds,
                AgentType.CONVERSATION.name(),
                draft.draftVersion(),
                new ConversationExperience(
                        draft.openingMessage(),
                        draft.suggestedQuestions()),
                new AgentExecutionSnapshot.AvatarReference(
                        draft.avatarStorageType(),
                        draft.avatarBucket(),
                        draft.avatarObjectKey()),
                new AgentExecutionSnapshot.GenerationConfiguration(
                        draft.temperature(),
                        draft.contextMessageCount()),
                new AgentExecutionSnapshot.RoutingConfiguration(
                        draft.intentRoutingEnabled(),
                        draft.intentModelConfigId(),
                        draft.fallbackPolicy(),
                        draft.fallbackMessage(),
                        intentRoutingService.snapshotRoutes(agentId)),
                toolBindings);
    }

    /**
     * 校验 Agent 类型是否为对话 Agent。
     *
     * @param agentId Agent 主键
     * @return Agent 记录
     */
    private AgentRecord requireConversationAgent(long agentId) {
        AgentRecord agent = agentRepository.findAgent(agentId)
                .orElseThrow(() -> new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "agent-not-found",
                        "Agent 不存在",
                        "Agent 不存在"));
        if (!AgentType.CONVERSATION.name().equals(agent.agentType())) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "agent-type-mismatch",
                    "Agent 类型不匹配",
                    "当前 Agent 是工作流 Agent，请进入工作流编辑器");
        }
        return agent;
    }

    /**
     * 校验并规范化对话草稿输入。
     *
     * @param command 对话草稿命令
     * @param current 当前持久化草稿
     * @return 规范化命令
     */
    private ValidatedCommand validate(
            ConversationAgentDraftCommand command,
            ConversationDraftRecord current) {
        if (command == null
                || command.name() == null
                || command.name().isBlank()
                || command.name().length() > 100
                || command.modelConfigId() <= 0
                || command.systemPrompt() == null
                || command.systemPrompt().isBlank()) {
            throw invalid("Agent 名称、对话模型和系统提示词不能为空");
        }
        if (command.description() != null && command.description().length() > 500) {
            throw invalid("Agent 说明不能超过 500 个字符");
        }
        AgentExecutionSnapshot.AvatarReference avatar = validateAvatar(
                command.avatarStorageType(),
                command.avatarBucket(),
                command.avatarObjectKey());
        requireCapability(command.modelConfigId(), "CHAT", "对话模型");
        List<KnowledgeBindingRecord> knowledgeBindings = normalizeKnowledgeBindings(
                command.knowledgeBindings(),
                command.knowledgeBaseIds());
        Set<Long> knowledgeBaseIds = knowledgeBindings.stream()
                .map(KnowledgeBindingRecord::knowledgeBaseId)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        List<KnowledgeBaseSummary> availableKnowledgeBases =
                knowledgeBaseAvailabilityApi.findAvailableKnowledgeBases(knowledgeBaseIds);
        Set<Long> availableIds = availableKnowledgeBases.stream()
                .map(KnowledgeBaseSummary::id)
                .collect(java.util.stream.Collectors.toSet());
        if (!availableIds.containsAll(knowledgeBaseIds)) {
            throw invalid("绑定的知识库不存在或不可用");
        }
        Set<Long> enabledKnowledgeBaseIds = knowledgeBindings.stream()
                .filter(KnowledgeBindingRecord::enabled)
                .map(KnowledgeBindingRecord::knowledgeBaseId)
                .collect(java.util.stream.Collectors.toSet());
        long embeddingModelCount = availableKnowledgeBases.stream()
                .filter(summary -> enabledKnowledgeBaseIds.contains(summary.id()))
                .map(KnowledgeBaseSummary::embeddingModelConfigId)
                .distinct()
                .count();
        if (embeddingModelCount > 1) {
            throw invalid("启用的知识库必须使用相同 Embedding 模型");
        }

        String retrievalMode = command.retrievalMode() == null
                ? "HYBRID"
                : command.retrievalMode().trim().toUpperCase();
        if (!RETRIEVAL_MODES.contains(retrievalMode)) {
            throw invalid("检索模式只能是 SEMANTIC、KEYWORD 或 HYBRID");
        }
        BigDecimal minimumRelevance = command.minimumRelevance();
        if (minimumRelevance != null
                && (minimumRelevance.compareTo(BigDecimal.ZERO) < 0
                || minimumRelevance.compareTo(BigDecimal.ONE) > 0)) {
            throw invalid("最低相关度必须在 0 到 1 之间");
        }
        if (command.citationTokenBudget() < 1 || command.citationTokenBudget() > 3000) {
            throw invalid("引用 Token 预算必须在 1 到 3000 之间");
        }
        Long rerankModelConfigId = command.rerankModelConfigId();
        if (rerankModelConfigId != null) {
            requireCapability(rerankModelConfigId, "RERANK", "重排模型");
        }
        String openingMessage = blankToNull(command.openingMessage());
        if (openingMessage != null && openingMessage.length() > 2000) {
            throw invalid("开场白不能超过 2000 个字符");
        }
        List<String> suggestedQuestions = normalizeSuggestedQuestions(
                command.suggestedQuestions());
        BigDecimal temperature = command.temperature() == null
                ? current.temperature()
                : command.temperature();
        if (temperature == null
                || temperature.compareTo(BigDecimal.ZERO) < 0
                || temperature.compareTo(BigDecimal.valueOf(2)) > 0) {
            throw invalid("模型温度必须在 0 到 2 之间");
        }
        int contextMessageCount = command.contextMessageCount() == null
                ? current.contextMessageCount()
                : command.contextMessageCount();
        if (contextMessageCount < 0 || contextMessageCount > 100) {
            throw invalid("上下文消息数量必须在 0 到 100 之间");
        }
        Integer topK = command.topK() == null ? current.topK() : command.topK();
        if (topK != null && (topK < 1 || topK > 100)) {
            throw invalid("TopK 必须在 1 到 100 之间");
        }
        String sortStrategy = command.sortStrategy() == null
                ? current.sortStrategy()
                : command.sortStrategy().trim().toUpperCase();
        if (sortStrategy == null || !SORT_STRATEGIES.contains(sortStrategy)) {
            throw invalid("排序策略只能是 SCORE 或 PRIORITY_WEIGHTED");
        }
        boolean intentRoutingEnabled = command.intentRoutingEnabled() == null
                ? current.intentRoutingEnabled()
                : command.intentRoutingEnabled();
        Long intentModelConfigId = command.intentModelConfigId() == null
                ? current.intentModelConfigId()
                : command.intentModelConfigId();
        if (intentModelConfigId != null) {
            requireCapability(intentModelConfigId, "CHAT", "意图识别模型");
        }
        String fallbackPolicy = command.fallbackPolicy() == null
                ? current.fallbackPolicy()
                : command.fallbackPolicy().trim().toUpperCase();
        if (!FALLBACK_POLICIES.contains(fallbackPolicy)) {
            throw invalid("知识未命中策略只能是 STRICT_KNOWLEDGE、KNOWLEDGE_FIRST 或 MODEL_FALLBACK");
        }
        String fallbackMessage = command.fallbackMessage() == null
                ? current.fallbackMessage()
                : blankToNull(command.fallbackMessage());
        if (fallbackMessage != null && fallbackMessage.length() > 2000) {
            throw invalid("知识未命中话术不能超过 2000 个字符");
        }
        return new ValidatedCommand(
                command.name().trim(),
                blankToNull(command.description()),
                avatar,
                command.modelConfigId(),
                command.systemPrompt().trim(),
                knowledgeBindings,
                openingMessage,
                suggestedQuestionsJson(suggestedQuestions),
                retrievalMode,
                minimumRelevance,
                command.citationTokenBudget(),
                rerankModelConfigId,
                command.queryOptimization(),
                temperature,
                contextMessageCount,
                topK,
                sortStrategy,
                intentRoutingEnabled,
                intentModelConfigId,
                fallbackPolicy,
                fallbackMessage);
    }

    /**
     * 校验头像对象引用完整且对象存在。
     *
     * @param storageType 存储类型
     * @param bucket 存储桶
     * @param objectKey 对象键
     * @return 规范化头像引用
     */
    private AgentExecutionSnapshot.AvatarReference validateAvatar(
            String storageType,
            String bucket,
            String objectKey) {
        String normalizedType = blankToNull(storageType);
        String normalizedBucket = blankToNull(bucket);
        String normalizedObjectKey = blankToNull(objectKey);
        if (normalizedType == null && normalizedBucket == null && normalizedObjectKey == null) {
            return AgentExecutionSnapshot.AvatarReference.empty();
        }
        if (!"MINIO".equalsIgnoreCase(normalizedType)
                || normalizedBucket == null
                || normalizedObjectKey == null) {
            throw invalid("头像存储类型、Bucket 和对象 Key 必须组成完整的 MinIO 引用");
        }
        try {
            if (objectStorage.metadata(normalizedBucket, normalizedObjectKey) == null) {
                throw invalid("头像对象不存在或不可用");
            }
        } catch (ObjectStorageException exception) {
            throw invalid("头像对象不存在或不可用");
        }
        return new AgentExecutionSnapshot.AvatarReference(
                "MINIO",
                normalizedBucket,
                normalizedObjectKey);
    }

    /**
     * 校验模型存在且具备指定能力。
     *
     * @param modelConfigId 模型主键
     * @param capability 模型能力
     * @param capabilityName 能力名称
     */
    private void requireCapability(long modelConfigId, String capability, String capabilityName) {
        ModelRuntimeConfiguration model;
        try {
            model = modelConfigurationService.resolve(modelConfigId);
        } catch (HaozGptProblemException exception) {
            throw invalid(capabilityName + "不存在或不可用");
        }
        if (model == null || !capability.equals(model.capability())) {
            throw invalid("只能引用可用的" + capabilityName);
        }
    }

    /**
     * 规范化知识库主键并拒绝重复项。
     *
     * @param values 知识库主键
     * @return 规范化集合
     */
    private List<KnowledgeBindingRecord> normalizeKnowledgeBindings(
            List<KnowledgeBindingCommand> bindings,
            List<Long> legacyKnowledgeBaseIds) {
        if (bindings == null) {
            if (legacyKnowledgeBaseIds == null) {
                return List.of();
            }
            return normalizeKnowledgeBaseIds(legacyKnowledgeBaseIds).stream()
                    .map(knowledgeBaseId -> new KnowledgeBindingRecord(
                            knowledgeBaseId,
                            true,
                            BigDecimal.ONE,
                            0,
                            "{}"))
                    .toList();
        }
        Set<Long> knowledgeBaseIds = new LinkedHashSet<>();
        List<KnowledgeBindingRecord> result = new ArrayList<>();
        for (KnowledgeBindingCommand binding : bindings) {
            if (binding == null
                    || binding.knowledgeBaseId() <= 0
                    || !knowledgeBaseIds.add(binding.knowledgeBaseId())) {
                throw invalid("知识库绑定主键必须是不重复的正数");
            }
            BigDecimal weight = binding.weight() == null ? BigDecimal.ONE : binding.weight();
            if (weight.compareTo(BigDecimal.ZERO) <= 0
                    || weight.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw invalid("知识库权重必须大于 0 且不超过 100");
            }
            JsonNode filter = validateKnowledgeFilter(binding.filterExpression());
            result.add(new KnowledgeBindingRecord(
                    binding.knowledgeBaseId(),
                    binding.enabled(),
                    weight,
                    binding.priority(),
                    writeJson(filter, "知识库过滤条件无法保存")));
        }
        return List.copyOf(result);
    }

    /**
     * 规范化知识库主键并拒绝重复项。
     *
     * @param values 知识库主键
     * @return 规范化集合
     */
    private Set<Long> normalizeKnowledgeBaseIds(List<Long> values) {
        Set<Long> result = new LinkedHashSet<>();
        for (Long value : values) {
            if (value == null || value <= 0 || !result.add(value)) {
                throw invalid("知识库主键必须是不重复的正数");
            }
        }
        return Set.copyOf(result);
    }

    /**
     * 校验首期支持的知识库过滤条件。
     *
     * @param filterExpression 过滤条件
     * @return 可持久化过滤条件
     */
    private JsonNode validateKnowledgeFilter(JsonNode filterExpression) {
        JsonNode filter = filterExpression == null
                ? objectMapper.createObjectNode()
                : filterExpression.deepCopy();
        if (!filter.isObject()) {
            throw invalid("知识库过滤条件必须是 JSON 对象");
        }
        for (String field : filter.propertyNames()) {
            if (!FILTER_FIELDS.contains(field)) {
                throw invalid("知识库过滤条件包含不支持的字段：" + field);
            }
        }
        JsonNode schemaVersion = filter.path("schemaVersion");
        if (!schemaVersion.isMissingNode()
                && (!schemaVersion.canConvertToInt() || schemaVersion.asInt() != 1)) {
            throw invalid("知识库过滤条件 schemaVersion 只支持 1");
        }
        validatePositiveLongArray(filter.path("documentIds"), "documentIds");
        validateTextArray(filter.path("fileNames"), "fileNames");
        return filter;
    }

    /**
     * 校验正数主键数组。
     *
     * @param values JSON 数组
     * @param fieldName 字段名
     */
    private void validatePositiveLongArray(JsonNode values, String fieldName) {
        if (values.isMissingNode()) {
            return;
        }
        if (!values.isArray()) {
            throw invalid("知识库过滤条件 " + fieldName + " 必须是数组");
        }
        Set<Long> ids = new LinkedHashSet<>();
        for (JsonNode value : values) {
            if (!value.canConvertToLong() || value.asLong() <= 0 || !ids.add(value.asLong())) {
                throw invalid("知识库过滤条件 " + fieldName + " 必须是不重复的正数");
            }
        }
    }

    /**
     * 校验非空文本数组。
     *
     * @param values JSON 数组
     * @param fieldName 字段名
     */
    private void validateTextArray(JsonNode values, String fieldName) {
        if (values.isMissingNode()) {
            return;
        }
        if (!values.isArray()) {
            throw invalid("知识库过滤条件 " + fieldName + " 必须是数组");
        }
        Set<String> texts = new LinkedHashSet<>();
        for (JsonNode value : values) {
            String text = value.isTextual() ? value.asString().trim() : "";
            if (text.isEmpty() || text.length() > 255 || !texts.add(text)) {
                throw invalid("知识库过滤条件 " + fieldName + " 必须是不重复的非空文本");
            }
        }
    }

    /**
     * 规范化预设问题。
     *
     * @param values 预设问题
     * @return 规范化问题
     */
    private List<String> normalizeSuggestedQuestions(List<String> values) {
        if (values == null) {
            return List.of();
        }
        if (values.size() > 10) {
            throw invalid("预设问题不能超过 10 条");
        }
        List<String> result = new ArrayList<>();
        for (String value : values) {
            String normalized = blankToNull(value);
            if (normalized == null || normalized.length() > 200) {
                throw invalid("预设问题不能为空且不能超过 200 个字符");
            }
            result.add(normalized);
        }
        return List.copyOf(result);
    }

    /**
     * 将预设问题写成 JSON 数组。
     *
     * @param questions 预设问题
     * @return JSON 数组文本
     */
    private String suggestedQuestionsJson(List<String> questions) {
        ArrayNode array = objectMapper.createArrayNode();
        questions.forEach(array::add);
        return writeJson(array, "预设问题无法保存");
    }

    /**
     * 将 JSON 节点写成文本。
     *
     * @param value JSON 节点
     * @param errorMessage 序列化失败说明
     * @return JSON 文本
     */
    private String writeJson(JsonNode value, String errorMessage) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw invalid(errorMessage);
        }
    }

    /**
     * 将数据库记录转换为接口视图。
     *
     * @param agent Agent 记录
     * @param draft 对话草稿
     * @param knowledgeBindings 知识库绑定
     * @return 对话草稿视图
     */
    private ConversationAgentDraftView toView(
            AgentRecord agent,
            ConversationDraftRecord draft,
            List<KnowledgeBindingRecord> knowledgeBindings) {
        List<KnowledgeBindingView> bindingViews = knowledgeBindings.stream()
                .map(this::toKnowledgeBindingView)
                .toList();
        List<Long> enabledKnowledgeBaseIds = bindingViews.stream()
                .filter(KnowledgeBindingView::enabled)
                .map(KnowledgeBindingView::knowledgeBaseId)
                .toList();
        return new ConversationAgentDraftView(
                agent.id(),
                agent.agentType(),
                agent.name(),
                agent.description(),
                agent.status(),
                agent.enabled(),
                agent.avatarStorageType(),
                agent.avatarBucket(),
                agent.avatarObjectKey(),
                agent.modelConfigId(),
                agent.systemPrompt(),
                draft.version(),
                enabledKnowledgeBaseIds,
                draft.openingMessage(),
                readQuestions(draft.suggestedQuestionsJson()),
                draft.retrievalMode(),
                draft.minimumRelevance(),
                draft.citationTokenBudget(),
                draft.rerankModelConfigId(),
                draft.queryOptimization(),
                draft.temperature(),
                draft.contextMessageCount(),
                draft.topK(),
                draft.sortStrategy(),
                bindingViews,
                draft.intentRoutingEnabled(),
                draft.intentModelConfigId(),
                draft.fallbackPolicy(),
                draft.fallbackMessage(),
                draft.updatedAt());
    }

    /**
     * 将持久化知识库绑定转换为接口视图。
     *
     * @param binding 持久化绑定
     * @return 知识库绑定视图
     */
    private KnowledgeBindingView toKnowledgeBindingView(KnowledgeBindingRecord binding) {
        try {
            return new KnowledgeBindingView(
                    binding.knowledgeBaseId(),
                    binding.enabled(),
                    binding.weight(),
                    binding.priority(),
                    objectMapper.readTree(binding.filterExpressionJson()));
        } catch (JacksonException exception) {
            throw new IllegalStateException("知识库过滤条件 JSON 无效", exception);
        }
    }

    /**
     * 读取预设问题数组。
     *
     * @param json JSON 数组文本
     * @return 问题列表
     */
    private List<String> readQuestions(String json) {
        try {
            JsonNode node = objectMapper.readTree(json);
            List<String> values = new ArrayList<>();
            if (node.isArray()) {
                node.forEach(item -> values.add(item.asString("")));
            }
            return List.copyOf(values);
        } catch (JacksonException exception) {
            throw new IllegalStateException("对话 Agent 预设问题 JSON 无效", exception);
        }
    }

    /**
     * 将空文本转换为空值。
     *
     * @param value 文本
     * @return 规范化文本
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 创建对话草稿输入错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "conversation-draft-invalid",
                "对话 Agent 配置校验失败",
                detail);
    }

    private record ValidatedCommand(
            String name,
            String description,
            AgentExecutionSnapshot.AvatarReference avatar,
            long modelConfigId,
            String systemPrompt,
            List<KnowledgeBindingRecord> knowledgeBindings,
            String openingMessage,
            String suggestedQuestionsJson,
            String retrievalMode,
            BigDecimal minimumRelevance,
            int citationTokenBudget,
            Long rerankModelConfigId,
            boolean queryOptimization,
            BigDecimal temperature,
            int contextMessageCount,
            Integer topK,
            String sortStrategy,
            boolean intentRoutingEnabled,
            Long intentModelConfigId,
            String fallbackPolicy,
            String fallbackMessage) {
    }

    /**
     * 对话 Agent 草稿保存请求。
     *
     * @param name Agent 名称
     * @param description Agent 说明
     * @param modelConfigId 对话模型主键
     * @param systemPrompt 系统提示词
     * @param knowledgeBaseIds 知识库主键
     * @param openingMessage 开场白
     * @param suggestedQuestions 预设问题
     * @param retrievalMode 检索模式
     * @param minimumRelevance 最低相关度
     * @param citationTokenBudget 引用 Token 预算
     * @param rerankModelConfigId Rerank 模型主键
     * @param queryOptimization 是否优化检索问题
     * @param avatarStorageType 头像存储类型
     * @param avatarBucket 头像存储桶
     * @param avatarObjectKey 头像对象键
     * @param temperature 模型生成温度
     * @param contextMessageCount 上下文消息数量
     * @param topK 最终候选上限
     * @param sortStrategy 多知识库排序策略
     * @param knowledgeBindings 知识库绑定
     * @param intentRoutingEnabled 是否启用意图路由
     * @param intentModelConfigId 意图识别模型主键
     * @param fallbackPolicy 知识未命中策略
     * @param fallbackMessage 兜底话术
     */
    public record ConversationAgentDraftCommand(
            String name,
            String description,
            long modelConfigId,
            String systemPrompt,
            List<Long> knowledgeBaseIds,
            String openingMessage,
            List<String> suggestedQuestions,
            String retrievalMode,
            BigDecimal minimumRelevance,
            int citationTokenBudget,
            Long rerankModelConfigId,
            boolean queryOptimization,
            String avatarStorageType,
            String avatarBucket,
            String avatarObjectKey,
            BigDecimal temperature,
            Integer contextMessageCount,
            Integer topK,
            String sortStrategy,
            List<KnowledgeBindingCommand> knowledgeBindings,
            Boolean intentRoutingEnabled,
            Long intentModelConfigId,
            String fallbackPolicy,
            String fallbackMessage) {

        /**
         * 兼容尚未提交意图和兜底配置的完整调用。
         */
        public ConversationAgentDraftCommand(
                String name,
                String description,
                long modelConfigId,
                String systemPrompt,
                List<Long> knowledgeBaseIds,
                String openingMessage,
                List<String> suggestedQuestions,
                String retrievalMode,
                BigDecimal minimumRelevance,
                int citationTokenBudget,
                Long rerankModelConfigId,
                boolean queryOptimization,
                String avatarStorageType,
                String avatarBucket,
                String avatarObjectKey,
                BigDecimal temperature,
                Integer contextMessageCount,
                Integer topK,
                String sortStrategy,
                List<KnowledgeBindingCommand> knowledgeBindings) {
            this(
                    name,
                    description,
                    modelConfigId,
                    systemPrompt,
                    knowledgeBaseIds,
                    openingMessage,
                    suggestedQuestions,
                    retrievalMode,
                    minimumRelevance,
                    citationTokenBudget,
                    rerankModelConfigId,
                    queryOptimization,
                    avatarStorageType,
                    avatarBucket,
                    avatarObjectKey,
                    temperature,
                    contextMessageCount,
                    topK,
                    sortStrategy,
                    knowledgeBindings,
                    null,
                    null,
                    null,
                    null);
        }

        /**
         * 兼容尚未提交多知识库策略的调用，新增检索字段沿用当前草稿。
         *
         * @param name Agent 名称
         * @param description Agent 说明
         * @param modelConfigId 对话模型主键
         * @param systemPrompt 系统提示词
         * @param knowledgeBaseIds 知识库主键
         * @param openingMessage 开场白
         * @param suggestedQuestions 预设问题
         * @param retrievalMode 检索模式
         * @param minimumRelevance 最低相关度
         * @param citationTokenBudget 引用 Token 预算
         * @param rerankModelConfigId Rerank 模型主键
         * @param queryOptimization 是否优化检索问题
         * @param avatarStorageType 头像存储类型
         * @param avatarBucket 头像存储桶
         * @param avatarObjectKey 头像对象键
         * @param temperature 模型生成温度
         * @param contextMessageCount 上下文消息数量
         */
        public ConversationAgentDraftCommand(
                String name,
                String description,
                long modelConfigId,
                String systemPrompt,
                List<Long> knowledgeBaseIds,
                String openingMessage,
                List<String> suggestedQuestions,
                String retrievalMode,
                BigDecimal minimumRelevance,
                int citationTokenBudget,
                Long rerankModelConfigId,
                boolean queryOptimization,
                String avatarStorageType,
                String avatarBucket,
                String avatarObjectKey,
                BigDecimal temperature,
                Integer contextMessageCount) {
            this(
                    name,
                    description,
                    modelConfigId,
                    systemPrompt,
                    knowledgeBaseIds,
                    openingMessage,
                    suggestedQuestions,
                    retrievalMode,
                    minimumRelevance,
                    citationTokenBudget,
                    rerankModelConfigId,
                    queryOptimization,
                    avatarStorageType,
                    avatarBucket,
                    avatarObjectKey,
                    temperature,
                    contextMessageCount,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
        }

        /**
         * 兼容旧调用，新增字段使用数据库当前值或空头像。
         *
         * @param name Agent 名称
         * @param description Agent 说明
         * @param modelConfigId 对话模型主键
         * @param systemPrompt 系统提示词
         * @param knowledgeBaseIds 知识库主键
         * @param openingMessage 开场白
         * @param suggestedQuestions 预设问题
         * @param retrievalMode 检索模式
         * @param minimumRelevance 最低相关度
         * @param citationTokenBudget 引用 Token 预算
         * @param rerankModelConfigId Rerank 模型主键
         * @param queryOptimization 是否优化检索问题
         */
        public ConversationAgentDraftCommand(
                String name,
                String description,
                long modelConfigId,
                String systemPrompt,
                List<Long> knowledgeBaseIds,
                String openingMessage,
                List<String> suggestedQuestions,
                String retrievalMode,
                BigDecimal minimumRelevance,
                int citationTokenBudget,
                Long rerankModelConfigId,
                boolean queryOptimization) {
            this(
                    name,
                    description,
                    modelConfigId,
                    systemPrompt,
                    knowledgeBaseIds,
                    openingMessage,
                    suggestedQuestions,
                    retrievalMode,
                    minimumRelevance,
                    citationTokenBudget,
                    rerankModelConfigId,
                    queryOptimization,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
        }
    }

    /**
     * 对话 Agent 知识库绑定保存请求。
     *
     * @param knowledgeBaseId 知识库主键
     * @param enabled 是否参与检索
     * @param weight 融合权重
     * @param priority 优先级
     * @param filterExpression 过滤条件
     */
    public record KnowledgeBindingCommand(
            long knowledgeBaseId,
            boolean enabled,
            BigDecimal weight,
            int priority,
            JsonNode filterExpression) {
    }

    /**
     * 对话 Agent 草稿响应。
     *
     * @param id Agent 主键
     * @param agentType Agent 类型
     * @param name Agent 名称
     * @param description Agent 说明
     * @param status Agent 状态
     * @param enabled 是否启用
     * @param avatarStorageType 头像存储类型
     * @param avatarBucket 头像存储桶
     * @param avatarObjectKey 头像对象键
     * @param modelConfigId 对话模型主键
     * @param systemPrompt 系统提示词
     * @param draftVersion 草稿版本
     * @param knowledgeBaseIds 知识库主键
     * @param openingMessage 开场白
     * @param suggestedQuestions 预设问题
     * @param retrievalMode 检索模式
     * @param minimumRelevance 最低相关度
     * @param citationTokenBudget 引用 Token 预算
     * @param rerankModelConfigId Rerank 模型主键
     * @param queryOptimization 是否优化检索问题
     * @param temperature 模型生成温度
     * @param contextMessageCount 上下文消息数量
     * @param topK 最终候选上限
     * @param sortStrategy 多知识库排序策略
     * @param knowledgeBindings 知识库绑定
     * @param intentRoutingEnabled 是否启用意图路由
     * @param intentModelConfigId 意图识别模型主键
     * @param fallbackPolicy 知识未命中策略
     * @param fallbackMessage 兜底话术
     * @param updatedAt 更新时间
     */
    public record ConversationAgentDraftView(
            long id,
            String agentType,
            String name,
            String description,
            String status,
            boolean enabled,
            String avatarStorageType,
            String avatarBucket,
            String avatarObjectKey,
            long modelConfigId,
            String systemPrompt,
            long draftVersion,
            List<Long> knowledgeBaseIds,
            String openingMessage,
            List<String> suggestedQuestions,
            String retrievalMode,
            BigDecimal minimumRelevance,
            int citationTokenBudget,
            Long rerankModelConfigId,
            boolean queryOptimization,
            BigDecimal temperature,
            int contextMessageCount,
            Integer topK,
            String sortStrategy,
            List<KnowledgeBindingView> knowledgeBindings,
            boolean intentRoutingEnabled,
            Long intentModelConfigId,
            String fallbackPolicy,
            String fallbackMessage,
            java.time.OffsetDateTime updatedAt) {

        /**
         * 兼容尚未返回意图和兜底配置的草稿视图构造方式。
         *
         * @param id Agent 主键
         * @param agentType Agent 类型
         * @param name Agent 名称
         * @param description Agent 说明
         * @param status Agent 状态
         * @param enabled 是否启用
         * @param avatarStorageType 头像存储类型
         * @param avatarBucket 头像存储桶
         * @param avatarObjectKey 头像对象键
         * @param modelConfigId 对话模型主键
         * @param systemPrompt 系统提示词
         * @param draftVersion 草稿版本
         * @param knowledgeBaseIds 知识库主键
         * @param openingMessage 开场白
         * @param suggestedQuestions 预设问题
         * @param retrievalMode 检索模式
         * @param minimumRelevance 最低相关度
         * @param citationTokenBudget 引用 Token 预算
         * @param rerankModelConfigId Rerank 模型主键
         * @param queryOptimization 是否优化检索问题
         * @param temperature 模型生成温度
         * @param contextMessageCount 上下文消息数量
         * @param topK 最终候选上限
         * @param sortStrategy 排序策略
         * @param knowledgeBindings 知识库绑定
         * @param updatedAt 更新时间
         */
        public ConversationAgentDraftView(
                long id,
                String agentType,
                String name,
                String description,
                String status,
                boolean enabled,
                String avatarStorageType,
                String avatarBucket,
                String avatarObjectKey,
                long modelConfigId,
                String systemPrompt,
                long draftVersion,
                List<Long> knowledgeBaseIds,
                String openingMessage,
                List<String> suggestedQuestions,
                String retrievalMode,
                BigDecimal minimumRelevance,
                int citationTokenBudget,
                Long rerankModelConfigId,
                boolean queryOptimization,
                BigDecimal temperature,
                int contextMessageCount,
                Integer topK,
                String sortStrategy,
                List<KnowledgeBindingView> knowledgeBindings,
                java.time.OffsetDateTime updatedAt) {
            this(
                    id,
                    agentType,
                    name,
                    description,
                    status,
                    enabled,
                    avatarStorageType,
                    avatarBucket,
                    avatarObjectKey,
                    modelConfigId,
                    systemPrompt,
                    draftVersion,
                    knowledgeBaseIds,
                    openingMessage,
                    suggestedQuestions,
                    retrievalMode,
                    minimumRelevance,
                    citationTokenBudget,
                    rerankModelConfigId,
                    queryOptimization,
                    temperature,
                    contextMessageCount,
                    topK,
                    sortStrategy,
                    knowledgeBindings,
                    false,
                    null,
                    "KNOWLEDGE_FIRST",
                    null,
                    updatedAt);
        }
    }

    /**
     * 对话 Agent 知识库绑定视图。
     *
     * @param knowledgeBaseId 知识库主键
     * @param enabled 是否参与检索
     * @param weight 融合权重
     * @param priority 优先级
     * @param filterExpression 过滤条件
     */
    public record KnowledgeBindingView(
            long knowledgeBaseId,
            boolean enabled,
            BigDecimal weight,
            int priority,
            JsonNode filterExpression) {
    }
}
