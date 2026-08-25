package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.AgentRepository.AgentPageQuery;
import com.haozgpt.module.agent.repository.AgentRepository.AgentRecord;
import com.haozgpt.module.agent.repository.AgentRepository.WorkflowRecord;
import com.haozgpt.module.agent.repository.ConversationAgentRepository;
import com.haozgpt.module.agent.repository.ToolSkillRepository;
import com.haozgpt.module.agent.workflow.WorkflowValidator;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi.KnowledgeBaseSummary;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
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

@Service
public class AgentDraftService {

    private final AgentRepository repository;
    private final ToolSkillRepository toolSkillRepository;
    private final ToolSkillService toolSkillService;
    private final KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi;
    private final ModelRuntimeConfigurationService modelConfigurationService;
    private final WorkflowValidator workflowValidator;
    private final ObjectMapper objectMapper;
    private final ConversationAgentRepository conversationAgentRepository;
    private final ConversationAgentDraftService conversationAgentDraftService;

    /**
     * 创建 Agent 草稿服务。
     *
     * @param repository Agent 仓储
     * @param toolSkillRepository 工具技能仓储
     * @param toolSkillService 工具技能服务
     * @param knowledgeBaseAvailabilityApi 知识库可用性接口
     * @param modelConfigurationService 模型运行配置服务
     * @param workflowValidator 工作流校验器
     * @param objectMapper JSON 编解码器
     * @param conversationAgentRepository 对话 Agent 草稿仓储
     * @param conversationAgentDraftService 对话 Agent 草稿服务
     */
    public AgentDraftService(
            AgentRepository repository,
            ToolSkillRepository toolSkillRepository,
            ToolSkillService toolSkillService,
            KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi,
            ModelRuntimeConfigurationService modelConfigurationService,
            WorkflowValidator workflowValidator,
            ObjectMapper objectMapper,
            ConversationAgentRepository conversationAgentRepository,
            ConversationAgentDraftService conversationAgentDraftService) {
        this.repository = repository;
        this.toolSkillRepository = toolSkillRepository;
        this.toolSkillService = toolSkillService;
        this.knowledgeBaseAvailabilityApi = knowledgeBaseAvailabilityApi;
        this.modelConfigurationService = modelConfigurationService;
        this.workflowValidator = workflowValidator;
        this.objectMapper = objectMapper;
        this.conversationAgentRepository = conversationAgentRepository;
        this.conversationAgentDraftService = conversationAgentDraftService;
    }

    /**
     * 查询全部 Agent 草稿。
     *
     * @return Agent 草稿列表
     */
    public List<AgentDraftView> list() {
        return list((AgentType) null);
    }

    /**
     * 按 Agent 类型查询草稿列表。
     *
     * @param agentType Agent 类型，可为空
     * @return Agent 草稿列表
     */
    public List<AgentDraftView> list(AgentType agentType) {
        return repository.findAllAgents(agentType == null ? null : agentType.name())
                .stream()
                .map(this::toView)
                .toList();
    }

    /**
     * 按管理筛选条件分页查询 Agent。
     *
     * @param query 分页筛选条件
     * @return Agent 分页
     */
    public AgentDraftPage list(AgentDraftQuery query) {
        AgentDraftQuery normalized = normalizeQuery(query);
        var page = repository.findAgentPage(new AgentPageQuery(
                normalized.keyword(),
                normalized.agentType() == null ? null : normalized.agentType().name(),
                normalized.enabled(),
                normalized.status(),
                normalized.updatedFrom(),
                normalized.updatedTo(),
                (normalized.page() - 1) * normalized.size(),
                normalized.size()));
        long totalPages = page.total() == 0
                ? 0
                : (page.total() + normalized.size() - 1) / normalized.size();
        return new AgentDraftPage(
                normalized.page(),
                normalized.size(),
                page.total(),
                totalPages,
                page.items().stream().map(this::toView).toList());
    }

    /**
     * 查询一个 Agent 草稿及其最新工作流。
     *
     * @param agentId Agent 主键
     * @return Agent 草稿
     */
    public AgentDraftView get(long agentId) {
        return toView(requireAgent(agentId));
    }

    /**
     * 创建最小 Agent 草稿。
     *
     * @param command Agent 配置
     * @return 新 Agent 草稿
     */
    @Transactional
    public AgentDraftView create(AgentDraftCommand command) {
        ValidatedCommand validated = validateCommand(command);
        AgentRecord record = new AgentRecord(
                null,
                validated.name(),
                validated.description(),
                "DRAFT",
                validated.agentType().name(),
                true,
                null,
                null,
                null,
                validated.modelConfigId(),
                validated.systemPrompt(),
                0L,
                null);
        try {
            long agentId = repository.createAgent(record);
            repository.replaceKnowledgeBaseIds(agentId, validated.knowledgeBaseIds());
            if (validated.agentType() == AgentType.CONVERSATION) {
                conversationAgentRepository.createDefaultDraft(agentId);
            }
            return toView(requireAgent(agentId));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("Agent 名称或引用已存在");
        }
    }

    /**
     * 更新 Agent 草稿基础配置，不改写已有工作流版本。
     *
     * @param agentId Agent 主键
     * @param command Agent 配置
     * @return 更新后的 Agent 草稿
     */
    @Transactional
    public AgentDraftView update(long agentId, AgentDraftCommand command) {
        AgentRecord existing = requireAgent(agentId);
        if (command != null && command.agentType() != null
                && !command.agentType().name().equals(existing.agentType())) {
            throw typeMismatch();
        }
        ValidatedCommand validated = validateCommand(command);
        AgentRecord updated = new AgentRecord(
                existing.id(),
                validated.name(),
                validated.description(),
                existing.status(),
                existing.agentType(),
                existing.enabled(),
                existing.avatarStorageType(),
                existing.avatarBucket(),
                existing.avatarObjectKey(),
                validated.modelConfigId(),
                validated.systemPrompt(),
                existing.draftVersion(),
                existing.updatedAt());
        try {
            repository.updateAgent(updated);
            repository.replaceKnowledgeBaseIds(agentId, validated.knowledgeBaseIds());
            return toView(requireAgent(agentId));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("Agent 名称或引用已存在");
        }
    }

    /**
     * 更新 Agent 是否允许创建新运行。
     *
     * @param agentId Agent 主键
     * @param enabled 是否启用
     * @return 更新后的 Agent
     */
    @Transactional
    public AgentDraftView updateEnabled(long agentId, boolean enabled) {
        repository.lockAgent(agentId);
        requireAgent(agentId);
        if (!repository.updateEnabled(agentId, enabled)) {
            throw new HaozGptProblemException(
                    HttpStatus.NOT_FOUND,
                    "agent-not-found",
                    "Agent 不存在",
                    "Agent 不存在或已经归档");
        }
        return toView(requireAgent(agentId));
    }

    /**
     * 校验 Agent 当前允许创建新运行。
     *
     * @param agentId Agent 主键
     */
    public void requireEnabled(long agentId) {
        AgentRecord agent = requireAgent(agentId);
        if (!agent.enabled()) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "agent-disabled",
                    "Agent 已停用",
                    "Agent 已停用，不能创建新运行");
        }
    }

    /**
     * 归档一个没有线上版本的 Agent。
     *
     * @param agentId Agent 主键
     */
    @Transactional
    public void archive(long agentId) {
        repository.lockAgent(agentId);
        AgentRecord agent = requireAgent(agentId);
        if (!"DRAFT".equals(agent.status())) {
            throw new HaozGptProblemException(
                    HttpStatus.NOT_FOUND,
                    "agent-not-found",
                    "Agent 不存在",
                    "Agent 不存在或已经归档");
        }
        if (repository.hasCurrentPublication(agentId)) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "agent-publication-active",
                    "Agent 仍在线",
                    "请先下线当前发布版本，再归档 Agent");
        }
        if (!repository.archiveAgent(agentId)) {
            throw new HaozGptProblemException(
                    HttpStatus.NOT_FOUND,
                    "agent-not-found",
                    "Agent 不存在",
                    "Agent 不存在或已经归档");
        }
    }

    /**
     * 校验并保存新的工作流 JSON 草稿版本。
     *
     * @param agentId Agent 主键
     * @param workflow 工作流 JSON
     * @return 新工作流版本
     */
    @Transactional
    public WorkflowDraftView saveWorkflow(long agentId, JsonNode workflow) {
        AgentRecord agent = requireAgent(agentId);
        requireWorkflowAgent(agent);
        workflowValidator.validate(workflow);
        validateWorkflowReferences(agent, workflow);
        long version = repository.reserveNextWorkflowVersion(agentId);
        int schemaVersion = workflow.path("schemaVersion").asInt();
        repository.saveWorkflow(
                agentId,
                version,
                schemaVersion,
                writeJson(workflow));
        return new WorkflowDraftView(version, schemaVersion, workflow.deepCopy());
    }

    /**
     * 查询 Agent 最新工作流草稿。
     *
     * @param agentId Agent 主键
     * @return 最新工作流草稿
     */
    public WorkflowDraftView getLatestWorkflow(long agentId) {
        requireWorkflowAgent(requireAgent(agentId));
        return repository.findLatestWorkflow(agentId)
                .map(this::toWorkflowView)
                .orElseThrow(() -> new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "workflow-draft-not-found",
                        "工作流草稿不存在",
                        "该 Agent 尚未保存工作流草稿"));
    }

    /**
     * 读取并完整校验当前草稿，供调试和后续发布复用。
     *
     * @param agentId Agent 主键
     * @return 可执行草稿快照
     */
    public AgentExecutionSnapshot prepareDraftRun(long agentId) {
        AgentRecord agent = requireAgent(agentId);
        if (AgentType.CONVERSATION.name().equals(agent.agentType())) {
            return conversationAgentDraftService.prepareDraftRun(agentId);
        }
        return prepareWorkflowDraftRun(agent);
    }

    /**
     * 读取并完整校验当前工作流草稿。
     *
     * @param agentId Agent 主键
     * @return 可执行工作流快照
     */
    public AgentExecutionSnapshot prepareWorkflowDraftRun(long agentId) {
        return prepareWorkflowDraftRun(requireAgent(agentId));
    }

    /**
     * 使用已读取的 Agent 准备工作流执行快照。
     *
     * @param agent Agent 记录
     * @return 可执行工作流快照
     */
    private AgentExecutionSnapshot prepareWorkflowDraftRun(AgentRecord agent) {
        requireWorkflowAgent(agent);
        WorkflowDraftView workflow = getLatestWorkflow(agent.id());
        workflowValidator.validate(workflow.workflow());
        validateWorkflowReferences(agent, workflow.workflow());
        ToolSkillService.SkillRuntimeCapabilities skillCapabilities =
                toolSkillService.resolveBoundSkillCapabilities(agent.id());
        List<AgentExecutionSnapshot.ToolBindingConfiguration> toolBindings =
                toolSkillService.resolveExecutionToolBindings(
                        agent.id(),
                        skillCapabilities.toolIds());
        Set<Long> toolIds = toolBindings.stream()
                .map(AgentExecutionSnapshot.ToolBindingConfiguration::toolId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return new AgentExecutionSnapshot(
                agent.id(),
                agent.name(),
                agent.description(),
                agent.modelConfigId(),
                agent.systemPrompt(),
                workflow.version(),
                workflow.schemaVersion(),
                workflow.workflow(),
                skillCapabilities.prompt(),
                skillCapabilities.knowledgeBaseIds(),
                toolIds,
                AgentType.WORKFLOW.name(),
                workflow.version(),
                AgentExecutionSnapshot.ConversationExperience.empty(),
                new AgentExecutionSnapshot.AvatarReference(
                        agent.avatarStorageType(),
                        agent.avatarBucket(),
                        agent.avatarObjectKey()),
                AgentExecutionSnapshot.GenerationConfiguration.defaults(),
                AgentExecutionSnapshot.RoutingConfiguration.defaults(),
                toolBindings);
    }

    /**
     * 校验 Agent 输入、默认对话模型和知识库引用。
     *
     * @param command Agent 配置
     * @return 规范化配置
     */
    private ValidatedCommand validateCommand(AgentDraftCommand command) {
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
        requireChatModel(command.modelConfigId(), "Agent");
        Set<Long> knowledgeBaseIds = normalizedKnowledgeBaseIds(command.knowledgeBaseIds());
        requireActiveKnowledgeBases(knowledgeBaseIds);
        AgentType agentType = command.agentType() == null
                ? AgentType.WORKFLOW
                : command.agentType();
        return new ValidatedCommand(
                command.name().trim(),
                blankToNull(command.description()),
                command.modelConfigId(),
                command.systemPrompt().trim(),
                knowledgeBaseIds,
                agentType);
    }

    /**
     * 校验工作流引用的对话模型和知识库。
     *
     * @param agent Agent 草稿
     * @param workflow 工作流 JSON
     */
    private void validateWorkflowReferences(AgentRecord agent, JsonNode workflow) {
        requireChatModel(agent.modelConfigId(), "Agent");
        Set<Long> workflowKnowledgeBaseIds = new LinkedHashSet<>();
        List<Set<Long>> knowledgeNodeBaseIds = new ArrayList<>();
        Set<Long> workflowToolIds = new LinkedHashSet<>();
        ToolSkillService.SkillRuntimeCapabilities skillCapabilities =
                toolSkillService.resolveBoundSkillCapabilities(agent.id());
        for (JsonNode node : workflow.path("nodes")) {
            String nodeType = nodeType(node);
            JsonNode config = nodeConfig(node);
            if ("LLM".equals(nodeType) && config.has("modelConfigId")) {
                long modelConfigId = config.path("modelConfigId").asLong();
                requireChatModel(modelConfigId, "模型 " + modelConfigId);
            }
            if ("KNOWLEDGE".equals(nodeType)) {
                Set<Long> nodeKnowledgeBaseIds = new LinkedHashSet<>();
                for (JsonNode knowledgeBaseId : config.path("knowledgeBaseIds")) {
                    long value = knowledgeBaseId.asLong();
                    nodeKnowledgeBaseIds.add(value);
                }
                nodeKnowledgeBaseIds.addAll(skillCapabilities.knowledgeBaseIds());
                for (JsonNode binding : config.path("knowledgeBindings")) {
                    if (!binding.path("enabled").asBoolean(true)) {
                        nodeKnowledgeBaseIds.remove(
                                binding.path("knowledgeBaseId").asLong());
                    }
                }
                workflowKnowledgeBaseIds.addAll(nodeKnowledgeBaseIds);
                knowledgeNodeBaseIds.add(Set.copyOf(nodeKnowledgeBaseIds));
                if (config.has("rerankModelConfigId")) {
                    long modelConfigId = config.path("rerankModelConfigId").asLong();
                    requireModelCapability(
                            modelConfigId,
                            "RERANK",
                            "模型 " + modelConfigId,
                            "重排");
                }
            }
            if ("HTTP_TOOL".equals(nodeType)) {
                workflowToolIds.add(config.path("toolId").asLong());
            }
        }
        Set<Long> allowedKnowledgeBaseIds =
                new LinkedHashSet<>(repository.findKnowledgeBaseIds(agent.id()));
        allowedKnowledgeBaseIds.addAll(skillCapabilities.knowledgeBaseIds());
        for (Long knowledgeBaseId : workflowKnowledgeBaseIds) {
            if (!allowedKnowledgeBaseIds.contains(knowledgeBaseId)) {
                throw referenceInvalid("知识库 " + knowledgeBaseId + " 未绑定到当前 Agent 草稿");
            }
        }
        requireActiveKnowledgeBases(workflowKnowledgeBaseIds);
        knowledgeNodeBaseIds.forEach(this::requireCompatibleKnowledgeBases);
        Set<Long> boundEnabledToolIds =
                toolSkillRepository.findBoundEnabledToolIds(agent.id(), workflowToolIds);
        for (Long toolId : workflowToolIds) {
            if (!boundEnabledToolIds.contains(toolId)
                    && !skillCapabilities.toolIds().contains(toolId)) {
                throw referenceInvalid(
                        "工具 " + toolId + " 未绑定到当前 Agent 或不可用");
            }
        }
    }

    /**
     * 校验同一知识节点使用的知识库采用相同 Embedding 模型。
     *
     * @param knowledgeBaseIds 知识节点使用的知识库主键
     */
    private void requireCompatibleKnowledgeBases(Set<Long> knowledgeBaseIds) {
        if (knowledgeBaseIds.size() < 2) {
            return;
        }
        List<KnowledgeBaseSummary> knowledgeBases =
                knowledgeBaseAvailabilityApi.findAvailableKnowledgeBases(knowledgeBaseIds);
        if (knowledgeBases.size() != knowledgeBaseIds.size()) {
            throw referenceInvalid("知识节点引用的知识库不存在或不可用");
        }
        long embeddingModelCount = knowledgeBases.stream()
                .map(KnowledgeBaseSummary::embeddingModelConfigId)
                .distinct()
                .count();
        if (embeddingModelCount > 1) {
            throw referenceInvalid("同一知识节点的知识库必须使用相同 Embedding 模型");
        }
    }

    /**
     * 校验模型存在、启用且具有对话能力。
     *
     * @param modelConfigId 模型主键
     * @param referenceName 引用名称
     */
    private void requireChatModel(long modelConfigId, String referenceName) {
        requireModelCapability(modelConfigId, "CHAT", referenceName, "对话");
    }

    /**
     * 校验模型存在、启用且具备指定能力。
     *
     * @param modelConfigId 模型主键
     * @param expectedCapability 期望的模型能力
     * @param referenceName 引用名称
     * @param capabilityName 面向用户的能力名称
     */
    private void requireModelCapability(
            long modelConfigId,
            String expectedCapability,
            String referenceName,
            String capabilityName) {
        ModelRuntimeConfiguration model;
        try {
            model = modelConfigurationService.resolve(modelConfigId);
        } catch (HaozGptProblemException exception) {
            throw referenceInvalid(referenceName + " 引用的模型不存在或不可用");
        }
        if (model == null || !expectedCapability.equals(model.capability())) {
            throw referenceInvalid(referenceName + " 只能引用可用的" + capabilityName + "模型");
        }
    }

    /**
     * 校验知识库均存在且未归档。
     *
     * @param knowledgeBaseIds 知识库主键
     */
    private void requireActiveKnowledgeBases(Set<Long> knowledgeBaseIds) {
        Set<Long> activeIds =
                knowledgeBaseAvailabilityApi.findAvailableKnowledgeBaseIds(knowledgeBaseIds);
        for (Long knowledgeBaseId : knowledgeBaseIds) {
            if (!activeIds.contains(knowledgeBaseId)) {
                throw referenceInvalid("知识库 " + knowledgeBaseId + " 不存在或不可用");
            }
        }
    }

    /**
     * 规范化知识库主键并拒绝空值、非正数和重复项。
     *
     * @param knowledgeBaseIds 输入知识库主键
     * @return 规范化主键
     */
    private Set<Long> normalizedKnowledgeBaseIds(List<Long> knowledgeBaseIds) {
        if (knowledgeBaseIds == null) {
            return Set.of();
        }
        Set<Long> normalized = new LinkedHashSet<>();
        for (Long knowledgeBaseId : knowledgeBaseIds) {
            if (knowledgeBaseId == null
                    || knowledgeBaseId <= 0
                    || !normalized.add(knowledgeBaseId)) {
                throw invalid("知识库主键必须为不重复的正数");
            }
        }
        return Set.copyOf(normalized);
    }

    /**
     * 校验并规范化 Agent 管理分页条件。
     *
     * @param query 原始分页条件
     * @return 规范化分页条件
     */
    private AgentDraftQuery normalizeQuery(AgentDraftQuery query) {
        if (query == null || query.page() < 1 || query.size() < 1 || query.size() > 100) {
            throw invalid("分页参数无效");
        }
        String status = query.status() == null || query.status().isBlank()
                ? "DRAFT"
                : query.status().trim().toUpperCase();
        if (!Set.of("DRAFT", "ARCHIVED").contains(status)) {
            throw invalid("Agent 状态只能是 DRAFT 或 ARCHIVED");
        }
        if (query.updatedFrom() != null
                && query.updatedTo() != null
                && query.updatedFrom().isAfter(query.updatedTo())) {
            throw invalid("更新时间开始值不能晚于结束值");
        }
        return new AgentDraftQuery(
                query.page(),
                query.size(),
                blankToNull(query.keyword()),
                query.agentType(),
                query.enabled(),
                status,
                query.updatedFrom(),
                query.updatedTo());
    }

    /**
     * 查询必须存在的 Agent 草稿。
     *
     * @param agentId Agent 主键
     * @return Agent 记录
     */
    private AgentRecord requireAgent(long agentId) {
        return repository.findAgent(agentId)
                .orElseThrow(() -> new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "agent-not-found",
                        "Agent 不存在",
                        "Agent 不存在"));
    }

    /**
     * 转换 Agent 管理视图。
     *
     * @param agent Agent 记录
     * @return Agent 草稿视图
     */
    private AgentDraftView toView(AgentRecord agent) {
        WorkflowDraftView workflow = repository.findLatestWorkflow(agent.id())
                .map(this::toWorkflowView)
                .orElse(null);
        long draftVersion = agent.draftVersion();
        if (AgentType.CONVERSATION.name().equals(agent.agentType())) {
            draftVersion = conversationAgentRepository.findDraft(agent.id())
                    .map(ConversationAgentRepository.ConversationDraftRecord::version)
                    .orElse(0L);
        }
        return new AgentDraftView(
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
                draftVersion,
                new ArrayList<>(repository.findKnowledgeBaseIds(agent.id())),
                agent.updatedAt(),
                workflow);
    }

    /**
     * 转换工作流管理视图。
     *
     * @param workflow 工作流记录
     * @return 工作流草稿视图
     */
    private WorkflowDraftView toWorkflowView(WorkflowRecord workflow) {
        return new WorkflowDraftView(
                workflow.version(),
                workflow.schemaVersion(),
                readJson(workflow.workflowJson()));
    }

    /**
     * 读取节点类型并兼容当前 Vue Flow 数据结构。
     *
     * @param node 节点 JSON
     * @return 标准节点类型
     */
    private String nodeType(JsonNode node) {
        String type = node.path("type").asString("");
        if ("workflow".equalsIgnoreCase(type)) {
            type = node.path("data").path("kind").asString("");
        }
        return switch (type.toLowerCase()) {
            case "llm" -> "LLM";
            case "knowledge" -> "KNOWLEDGE";
            default -> type.toUpperCase();
        };
    }

    /**
     * 读取节点配置并兼容当前 Vue Flow 数据结构。
     *
     * @param node 节点 JSON
     * @return 节点配置
     */
    private JsonNode nodeConfig(JsonNode node) {
        return node.has("config")
                ? node.path("config")
                : node.path("data").path("config");
    }

    /**
     * 将工作流 JSON 序列化为数据库文本。
     *
     * @param workflow 工作流 JSON
     * @return JSON 文本
     */
    private String writeJson(JsonNode workflow) {
        try {
            return objectMapper.writeValueAsString(workflow);
        } catch (JacksonException exception) {
            throw invalid("工作流 JSON 无法保存");
        }
    }

    /**
     * 将数据库文本解析为工作流 JSON。
     *
     * @param workflowJson JSON 文本
     * @return 工作流 JSON
     */
    private JsonNode readJson(String workflowJson) {
        try {
            return objectMapper.readTree(workflowJson);
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的工作流 JSON 无效", exception);
        }
    }

    /**
     * 将空白说明转换为空值。
     *
     * @param value 输入文本
     * @return 非空文本或空值
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 创建 Agent 输入错误。
     *
     * @param detail 错误说明
     * @return 输入错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "validation-failed",
                "Agent 配置校验失败",
                detail);
    }

    /**
     * 创建 Agent 引用错误。
     *
     * @param detail 错误说明
     * @return 引用错误
     */
    private HaozGptProblemException referenceInvalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "agent-reference-invalid",
                "Agent 引用无效",
                detail);
    }

    /**
     * 创建 Agent 配置冲突错误。
     *
     * @param detail 错误说明
     * @return 冲突错误
     */
    private HaozGptProblemException conflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "agent-conflict",
                "Agent 配置冲突",
                detail);
    }

    /**
     * 校验工作流接口只能处理工作流 Agent。
     *
     * @param agent Agent 记录
     */
    private void requireWorkflowAgent(AgentRecord agent) {
        if (!AgentType.WORKFLOW.name().equals(agent.agentType())) {
            throw typeMismatch();
        }
    }

    /**
     * 创建 Agent 类型不匹配错误。
     *
     * @return 类型冲突
     */
    private HaozGptProblemException typeMismatch() {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "agent-type-mismatch",
                "Agent 类型不匹配",
                "当前 Agent 是对话 Agent，请进入对话编辑器");
    }

    private record ValidatedCommand(
            String name,
            String description,
            long modelConfigId,
            String systemPrompt,
            Set<Long> knowledgeBaseIds,
            AgentType agentType) {
    }

    public record AgentDraftCommand(
            String name,
            String description,
            long modelConfigId,
            String systemPrompt,
            List<Long> knowledgeBaseIds,
            AgentType agentType) {

        /**
         * 兼容旧内部调用，未提供类型时按工作流 Agent 处理。
         *
         * @param name Agent 名称
         * @param description Agent 说明
         * @param modelConfigId 模型主键
         * @param systemPrompt 系统提示词
         * @param knowledgeBaseIds 知识库主键
         */
        public AgentDraftCommand(
                String name,
                String description,
                long modelConfigId,
                String systemPrompt,
                List<Long> knowledgeBaseIds) {
            this(
                    name,
                    description,
                    modelConfigId,
                    systemPrompt,
                    knowledgeBaseIds,
                    AgentType.WORKFLOW);
        }
    }

    public record AgentDraftView(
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
            OffsetDateTime updatedAt,
            WorkflowDraftView workflow) {

        /**
         * 兼容旧测试和旧调用方，旧视图按工作流 Agent 处理。
         *
         * @param id Agent 主键
         * @param name Agent 名称
         * @param description Agent 说明
         * @param status Agent 状态
         * @param modelConfigId 模型主键
         * @param systemPrompt 系统提示词
         * @param draftVersion 草稿版本
         * @param knowledgeBaseIds 知识库主键
         * @param updatedAt 更新时间
         * @param workflow 工作流草稿
         */
        public AgentDraftView(
                long id,
                String name,
                String description,
                String status,
                long modelConfigId,
                String systemPrompt,
                long draftVersion,
                List<Long> knowledgeBaseIds,
                OffsetDateTime updatedAt,
                WorkflowDraftView workflow) {
            this(
                    id,
                    AgentType.WORKFLOW.name(),
                    name,
                    description,
                    status,
                    true,
                    null,
                    null,
                    null,
                    modelConfigId,
                    systemPrompt,
                    draftVersion,
                    knowledgeBaseIds,
                    updatedAt,
                    workflow);
        }
    }

    public record AgentDraftQuery(
            int page,
            int size,
            String keyword,
            AgentType agentType,
            Boolean enabled,
            String status,
            OffsetDateTime updatedFrom,
            OffsetDateTime updatedTo) {
    }

    public record AgentDraftPage(
            int page,
            int size,
            long total,
            long totalPages,
            List<AgentDraftView> items) {
    }

    public record WorkflowDraftView(
            long version,
            int schemaVersion,
            JsonNode workflow) {
    }

}
