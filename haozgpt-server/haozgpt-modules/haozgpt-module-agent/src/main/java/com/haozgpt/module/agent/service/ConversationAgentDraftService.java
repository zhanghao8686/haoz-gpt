package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.AgentRepository.AgentRecord;
import com.haozgpt.module.agent.repository.ConversationAgentRepository;
import com.haozgpt.module.agent.repository.ConversationAgentRepository.ConversationDraftCommand;
import com.haozgpt.module.agent.repository.ConversationAgentRepository.ConversationDraftRecord;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.ConversationExperience;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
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

    private final AgentRepository agentRepository;
    private final ConversationAgentRepository conversationRepository;
    private final KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi;
    private final ModelRuntimeConfigurationService modelConfigurationService;
    private final ObjectMapper objectMapper;
    private final ConversationExecutionPlanFactory executionPlanFactory;

    /**
     * 创建对话 Agent 草稿服务。
     *
     * @param agentRepository Agent 公共仓储
     * @param conversationRepository 对话草稿仓储
     * @param knowledgeBaseAvailabilityApi 知识库可用性接口
     * @param modelConfigurationService 模型运行配置服务
     * @param objectMapper JSON 编解码器
     * @param executionPlanFactory 对话执行计划工厂
     */
    public ConversationAgentDraftService(
            AgentRepository agentRepository,
            ConversationAgentRepository conversationRepository,
            KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi,
            ModelRuntimeConfigurationService modelConfigurationService,
            ObjectMapper objectMapper,
            ConversationExecutionPlanFactory executionPlanFactory) {
        this.agentRepository = agentRepository;
        this.conversationRepository = conversationRepository;
        this.knowledgeBaseAvailabilityApi = knowledgeBaseAvailabilityApi;
        this.modelConfigurationService = modelConfigurationService;
        this.objectMapper = objectMapper;
        this.executionPlanFactory = executionPlanFactory;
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
        return toView(agent, draft, agentRepository.findKnowledgeBaseIds(agentId));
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
        ValidatedCommand validated = validate(command);
        try {
            conversationRepository.createDefaultDraft(agentId);
            agentRepository.updateAgent(new AgentRecord(
                    existing.id(),
                    validated.name(),
                    validated.description(),
                    existing.status(),
                    existing.agentType(),
                    validated.modelConfigId(),
                    validated.systemPrompt(),
                    existing.draftVersion(),
                    existing.updatedAt()));
            agentRepository.replaceKnowledgeBaseIds(agentId, validated.knowledgeBaseIds());
            conversationRepository.updateDraft(new ConversationDraftCommand(
                    agentId,
                    validated.openingMessage(),
                    validated.suggestedQuestionsJson(),
                    validated.retrievalMode(),
                    validated.minimumRelevance(),
                    validated.citationTokenBudget(),
                    validated.rerankModelConfigId(),
                    validated.queryOptimization()));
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
        return new AgentExecutionSnapshot(
                draft.id(),
                draft.name(),
                draft.description(),
                draft.modelConfigId(),
                draft.systemPrompt(),
                draft.draftVersion(),
                1,
                executionPlanFactory.create(draft),
                "",
                Set.copyOf(draft.knowledgeBaseIds()),
                Set.of(),
                AgentType.CONVERSATION.name(),
                draft.draftVersion(),
                new ConversationExperience(
                        draft.openingMessage(),
                        draft.suggestedQuestions()));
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
     * @return 规范化命令
     */
    private ValidatedCommand validate(ConversationAgentDraftCommand command) {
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
        requireCapability(command.modelConfigId(), "CHAT", "对话模型");
        Set<Long> knowledgeBaseIds = normalizeKnowledgeBaseIds(command.knowledgeBaseIds());
        Set<Long> activeIds =
                knowledgeBaseAvailabilityApi.findAvailableKnowledgeBaseIds(knowledgeBaseIds);
        if (!activeIds.containsAll(knowledgeBaseIds)) {
            throw invalid("绑定的知识库不存在或不可用");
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
        return new ValidatedCommand(
                command.name().trim(),
                blankToNull(command.description()),
                command.modelConfigId(),
                command.systemPrompt().trim(),
                knowledgeBaseIds,
                openingMessage,
                suggestedQuestionsJson(suggestedQuestions),
                retrievalMode,
                minimumRelevance,
                command.citationTokenBudget(),
                rerankModelConfigId,
                command.queryOptimization());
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
    private Set<Long> normalizeKnowledgeBaseIds(List<Long> values) {
        if (values == null) {
            return Set.of();
        }
        Set<Long> result = new LinkedHashSet<>();
        for (Long value : values) {
            if (value == null || value <= 0 || !result.add(value)) {
                throw invalid("知识库主键必须是不重复的正数");
            }
        }
        return Set.copyOf(result);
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
        try {
            return objectMapper.writeValueAsString(array);
        } catch (JacksonException exception) {
            throw invalid("预设问题无法保存");
        }
    }

    /**
     * 将数据库记录转换为接口视图。
     *
     * @param agent Agent 记录
     * @param draft 对话草稿
     * @param knowledgeBaseIds 知识库主键
     * @return 对话草稿视图
     */
    private ConversationAgentDraftView toView(
            AgentRecord agent,
            ConversationDraftRecord draft,
            Set<Long> knowledgeBaseIds) {
        return new ConversationAgentDraftView(
                agent.id(),
                agent.agentType(),
                agent.name(),
                agent.description(),
                agent.status(),
                agent.modelConfigId(),
                agent.systemPrompt(),
                draft.version(),
                new ArrayList<>(knowledgeBaseIds),
                draft.openingMessage(),
                readQuestions(draft.suggestedQuestionsJson()),
                draft.retrievalMode(),
                draft.minimumRelevance(),
                draft.citationTokenBudget(),
                draft.rerankModelConfigId(),
                draft.queryOptimization(),
                draft.updatedAt());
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
            long modelConfigId,
            String systemPrompt,
            Set<Long> knowledgeBaseIds,
            String openingMessage,
            String suggestedQuestionsJson,
            String retrievalMode,
            BigDecimal minimumRelevance,
            int citationTokenBudget,
            Long rerankModelConfigId,
            boolean queryOptimization) {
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
            boolean queryOptimization) {
    }

    /**
     * 对话 Agent 草稿响应。
     *
     * @param id Agent 主键
     * @param agentType Agent 类型
     * @param name Agent 名称
     * @param description Agent 说明
     * @param status Agent 状态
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
     * @param updatedAt 更新时间
     */
    public record ConversationAgentDraftView(
            long id,
            String agentType,
            String name,
            String description,
            String status,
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
            java.time.OffsetDateTime updatedAt) {
    }
}
