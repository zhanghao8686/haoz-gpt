package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.IntentRouteRepository;
import com.haozgpt.module.agent.repository.IntentRouteRepository.IntentRouteRecord;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.IntentRouteDefinition;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.RoutingConfiguration;
import com.haozgpt.web.error.HaozGptProblemException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 管理并执行对话 Agent 的意图识别和目标路由。
 */
@Service
public class IntentRoutingService {

    private static final Set<String> RECOGNITION_MODES = Set.of("RULE", "MODEL", "HYBRID");
    private static final Set<String> TARGET_TYPES = Set.of(
            "KNOWLEDGE_QA",
            "SMALL_TALK",
            "BUSINESS_CONSULT",
            "HUMAN_SERVICE",
            "REFUSAL",
            "SAFETY_SENSITIVE",
            "PROCESS_HANDLING");
    private static final Set<String> RULE_FIELDS =
            Set.of("schemaVersion", "keywords", "matchMode");

    private final AgentRepository agentRepository;
    private final IntentRouteRepository repository;
    private final AgentModelInvoker modelInvoker;
    private final ObjectMapper objectMapper;

    /**
     * 创建意图路由服务。
     *
     * @param agentRepository Agent 仓储
     * @param repository 意图路由仓储
     * @param modelInvoker Agent 模型调用器
     * @param objectMapper JSON 编解码器
     */
    public IntentRoutingService(
            AgentRepository agentRepository,
            IntentRouteRepository repository,
            AgentModelInvoker modelInvoker,
            ObjectMapper objectMapper) {
        this.agentRepository = agentRepository;
        this.repository = repository;
        this.modelInvoker = modelInvoker;
        this.objectMapper = objectMapper;
    }

    /**
     * 查询一个对话 Agent 的全部意图路由。
     *
     * @param agentId Agent 主键
     * @return 路由列表
     */
    public List<IntentRouteView> list(long agentId) {
        requireConversationAgent(agentId);
        return repository.findByAgentId(agentId).stream().map(this::toView).toList();
    }

    /**
     * 创建一条意图路由。
     *
     * @param agentId Agent 主键
     * @param command 路由配置
     * @return 新路由
     */
    @Transactional
    public IntentRouteView create(long agentId, IntentRouteCommand command) {
        requireConversationAgent(agentId);
        ValidatedRoute route = validate(command);
        try {
            return toView(repository.create(route.toRecord(null, agentId)));
        } catch (DataIntegrityViolationException exception) {
            throw invalid("意图编码重复，或已经存在启用的默认路由");
        }
    }

    /**
     * 更新一条意图路由。
     *
     * @param agentId Agent 主键
     * @param routeId 路由主键
     * @param command 路由配置
     * @return 更新后的路由
     */
    @Transactional
    public IntentRouteView update(
            long agentId,
            long routeId,
            IntentRouteCommand command) {
        requireConversationAgent(agentId);
        ValidatedRoute route = validate(command);
        try {
            return repository.update(route.toRecord(routeId, agentId))
                    .map(this::toView)
                    .orElseThrow(this::notFound);
        } catch (DataIntegrityViolationException exception) {
            throw invalid("意图编码重复，或已经存在启用的默认路由");
        }
    }

    /**
     * 删除一条意图路由。
     *
     * @param agentId Agent 主键
     * @param routeId 路由主键
     */
    @Transactional
    public void delete(long agentId, long routeId) {
        requireConversationAgent(agentId);
        if (!repository.delete(agentId, routeId)) {
            throw notFound();
        }
    }

    /**
     * 使用发布快照识别当前消息的最终意图。
     *
     * @param configuration 路由配置
     * @param defaultModelConfigId Agent 默认对话模型
     * @param message 用户消息
     * @return 最终路由决策
     */
    public IntentDecision detect(
            RoutingConfiguration configuration,
            long defaultModelConfigId,
            String message) {
        if (configuration == null || !configuration.enabled()) {
            return IntentDecision.none();
        }
        List<IntentRouteDefinition> routes = configuration.routes().stream()
                .filter(IntentRouteDefinition::enabled)
                .sorted(routeComparator())
                .toList();
        for (IntentRouteDefinition route : routes) {
            if (!route.defaultRoute()
                    && supportsRule(route.recognitionMode())
                    && matchesRule(route.recognitionConfig(), message)) {
                return decision(route, route.recognitionMode(), false);
            }
        }
        List<IntentRouteDefinition> modelRoutes = routes.stream()
                .filter(route -> !route.defaultRoute())
                .filter(route -> supportsModel(route.recognitionMode()))
                .toList();
        if (!modelRoutes.isEmpty()) {
            long modelConfigId = configuration.modelConfigId() == null
                    ? defaultModelConfigId
                    : configuration.modelConfigId();
            try {
                String intentCode = modelInvoker.detectIntent(
                        modelConfigId,
                        message,
                        modelRoutes);
                for (IntentRouteDefinition route : modelRoutes) {
                    if (route.intentCode().equals(intentCode)) {
                        return decision(route, route.recognitionMode(), true);
                    }
                }
            } catch (RuntimeException ignored) {
                // 模型识别失败时继续使用已固化的默认路由。
            }
        }
        boolean modelCalled = !modelRoutes.isEmpty();
        return routes.stream()
                .filter(IntentRouteDefinition::defaultRoute)
                .findFirst()
                .map(route -> decision(route, "DEFAULT", modelCalled))
                .orElseGet(() -> IntentDecision.none(modelCalled));
    }

    /**
     * 将持久化路由转换为发布快照定义。
     *
     * @param agentId Agent 主键
     * @return 路由定义
     */
    public List<IntentRouteDefinition> snapshotRoutes(long agentId) {
        return repository.findByAgentId(agentId).stream()
                .map(this::toDefinition)
                .toList();
    }

    /**
     * 判断识别方式是否包含规则。
     *
     * @param recognitionMode 识别方式
     * @return 是否使用规则
     */
    private boolean supportsRule(String recognitionMode) {
        return "RULE".equals(recognitionMode) || "HYBRID".equals(recognitionMode);
    }

    /**
     * 判断识别方式是否包含模型。
     *
     * @param recognitionMode 识别方式
     * @return 是否使用模型
     */
    private boolean supportsModel(String recognitionMode) {
        return "MODEL".equals(recognitionMode) || "HYBRID".equals(recognitionMode);
    }

    /**
     * 使用受限关键词配置匹配用户消息。
     *
     * @param config 识别配置
     * @param message 用户消息
     * @return 是否命中
     */
    private boolean matchesRule(JsonNode config, String message) {
        if (config == null || !config.path("keywords").isArray()) {
            return false;
        }
        String normalizedMessage = message == null
                ? ""
                : message.toLowerCase(Locale.ROOT);
        List<String> keywords = new ArrayList<>();
        config.path("keywords").forEach(value -> {
            String keyword = value.asString("").trim().toLowerCase(Locale.ROOT);
            if (!keyword.isEmpty()) {
                keywords.add(keyword);
            }
        });
        if (keywords.isEmpty()) {
            return false;
        }
        boolean all = "ALL".equals(config.path("matchMode").asString("ANY"));
        return all
                ? keywords.stream().allMatch(normalizedMessage::contains)
                : keywords.stream().anyMatch(normalizedMessage::contains);
    }

    /**
     * 安全和拒答路由优先，其余路由按配置优先级执行。
     *
     * @return 路由排序器
     */
    private Comparator<IntentRouteDefinition> routeComparator() {
        return Comparator
                .comparingInt((IntentRouteDefinition route) ->
                        securityRank(route.targetType()))
                .thenComparing(
                        IntentRouteDefinition::priority,
                        Comparator.reverseOrder())
                .thenComparingLong(IntentRouteDefinition::id);
    }

    /**
     * 返回安全目标的排序等级。
     *
     * @param targetType 目标类型
     * @return 越小越优先
     */
    private int securityRank(String targetType) {
        return switch (targetType) {
            case "SAFETY_SENSITIVE" -> 0;
            case "REFUSAL" -> 1;
            default -> 2;
        };
    }

    /**
     * 校验意图路由管理输入。
     *
     * @param command 路由命令
     * @return 规范化路由
     */
    private ValidatedRoute validate(IntentRouteCommand command) {
        if (command == null
                || blank(command.intentCode())
                || command.intentCode().trim().length() > 64
                || blank(command.name())
                || command.name().trim().length() > 100) {
            throw invalid("意图编码和名称不能为空，且不能超过字段长度");
        }
        if (command.description() != null && command.description().trim().length() > 500) {
            throw invalid("意图说明不能超过 500 个字符");
        }
        String recognitionMode = upper(command.recognitionMode(), "RULE");
        String targetType = upper(command.targetType(), null);
        if (!RECOGNITION_MODES.contains(recognitionMode)) {
            throw invalid("识别方式只能是 RULE、MODEL 或 HYBRID");
        }
        if (!TARGET_TYPES.contains(targetType)) {
            throw invalid("意图路由目标类型不受支持");
        }
        JsonNode recognitionConfig = object(command.recognitionConfig(), "识别配置");
        for (String field : recognitionConfig.propertyNames()) {
            if (!RULE_FIELDS.contains(field)) {
                throw invalid("识别配置包含不支持的字段：" + field);
            }
        }
        JsonNode schemaVersion = recognitionConfig.path("schemaVersion");
        if (!schemaVersion.isMissingNode()
                && (!schemaVersion.canConvertToInt() || schemaVersion.asInt() != 1)) {
            throw invalid("识别配置 schemaVersion 只支持 1");
        }
        validateKeywords(recognitionMode, command.defaultRoute(), recognitionConfig);
        JsonNode targetConfig = object(command.targetConfig(), "目标配置");
        return new ValidatedRoute(
                command.intentCode().trim(),
                command.name().trim(),
                blank(command.description()) ? null : command.description().trim(),
                recognitionMode,
                recognitionConfig,
                targetType,
                targetConfig,
                command.priority(),
                command.enabled(),
                command.defaultRoute());
    }

    /**
     * 校验首期关键词规则。
     *
     * @param recognitionMode 识别方式
     * @param defaultRoute 是否默认路由
     * @param config 识别配置
     */
    private void validateKeywords(
            String recognitionMode,
            boolean defaultRoute,
            JsonNode config) {
        JsonNode keywords = config.path("keywords");
        if (keywords.isMissingNode()) {
            if (!defaultRoute && supportsRule(recognitionMode)) {
                throw invalid("规则或混合识别必须配置 keywords");
            }
            return;
        }
        if (!keywords.isArray() || keywords.isEmpty() || keywords.size() > 20) {
            throw invalid("keywords 必须是 1 到 20 个关键词的数组");
        }
        for (JsonNode value : keywords) {
            String keyword = value.isTextual() ? value.asString().trim() : "";
            if (keyword.isEmpty() || keyword.length() > 100) {
                throw invalid("每个关键词必须是 1 到 100 个字符的文本");
            }
        }
        String matchMode = config.path("matchMode").asString("ANY");
        if (!Set.of("ANY", "ALL").contains(matchMode)) {
            throw invalid("matchMode 只能是 ANY 或 ALL");
        }
    }

    /**
     * 确认 Agent 存在且为对话 Agent。
     *
     * @param agentId Agent 主键
     */
    private void requireConversationAgent(long agentId) {
        var agent = agentRepository.findAgent(agentId).orElseThrow(() ->
                new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "agent-not-found",
                        "Agent 不存在",
                        "Agent 不存在"));
        if (!AgentType.CONVERSATION.name().equals(agent.agentType())) {
            throw invalid("只有对话 Agent 可以配置意图路由");
        }
    }

    /**
     * 将数据库记录转换为管理视图。
     *
     * @param route 路由记录
     * @return 管理视图
     */
    private IntentRouteView toView(IntentRouteRecord route) {
        IntentRouteDefinition definition = toDefinition(route);
        return new IntentRouteView(
                definition.id(),
                route.agentId(),
                definition.intentCode(),
                definition.name(),
                definition.description(),
                definition.recognitionMode(),
                definition.recognitionConfig(),
                definition.targetType(),
                definition.targetConfig(),
                definition.priority(),
                definition.enabled(),
                definition.defaultRoute(),
                route.createdAt(),
                route.updatedAt());
    }

    /**
     * 将数据库记录转换为不可变路由定义。
     *
     * @param route 路由记录
     * @return 路由定义
     */
    private IntentRouteDefinition toDefinition(IntentRouteRecord route) {
        try {
            return new IntentRouteDefinition(
                    route.id(),
                    route.intentCode(),
                    route.name(),
                    route.description(),
                    route.recognitionMode(),
                    objectMapper.readTree(route.recognitionConfigJson()),
                    route.targetType(),
                    objectMapper.readTree(route.targetConfigJson()),
                    route.priority(),
                    route.enabled(),
                    route.defaultRoute());
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的意图路由 JSON 无效", exception);
        }
    }

    /**
     * 生成匹配后的路由决策。
     *
     * @param route 命中的路由
     * @param method 最终识别方式
     * @param modelCalled 是否调用了意图识别模型
     * @return 路由决策
     */
    private IntentDecision decision(
            IntentRouteDefinition route,
            String method,
            boolean modelCalled) {
        return new IntentDecision(
                true,
                route.intentCode(),
                method,
                route.targetType(),
                route.targetConfig(),
                modelCalled);
    }

    /**
     * 将可空 JSON 配置规范为对象。
     *
     * @param value 配置
     * @param fieldName 字段名称
     * @return JSON 对象
     */
    private JsonNode object(JsonNode value, String fieldName) {
        JsonNode normalized = value == null ? objectMapper.createObjectNode() : value.deepCopy();
        if (!normalized.isObject()) {
            throw invalid(fieldName + "必须是 JSON 对象");
        }
        return normalized;
    }

    /**
     * 返回规范化大写值。
     *
     * @param value 原值
     * @param defaultValue 默认值
     * @return 大写值
     */
    private String upper(String value, String defaultValue) {
        return blank(value) ? defaultValue : value.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 判断文本是否为空。
     *
     * @param value 文本
     * @return 是否为空
     */
    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 创建路由配置校验错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "intent-route-invalid",
                "意图路由配置校验失败",
                detail);
    }

    /**
     * 创建路由不存在错误。
     *
     * @return 业务错误
     */
    private HaozGptProblemException notFound() {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "intent-route-not-found",
                "意图路由不存在",
                "意图路由不存在");
    }

    private record ValidatedRoute(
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
         * 转换为持久化记录。
         *
         * @param id 路由主键
         * @param agentId Agent 主键
         * @return 持久化记录
         */
        private IntentRouteRecord toRecord(Long id, long agentId) {
            return new IntentRouteRecord(
                    id,
                    agentId,
                    intentCode,
                    name,
                    description,
                    recognitionMode,
                    recognitionConfig.toString(),
                    targetType,
                    targetConfig.toString(),
                    priority,
                    enabled,
                    defaultRoute,
                    null,
                    null);
        }
    }

    /**
     * 意图路由保存命令。
     */
    public record IntentRouteCommand(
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
    }

    /**
     * 意图路由管理视图。
     */
    public record IntentRouteView(
            long id,
            long agentId,
            String intentCode,
            String name,
            String description,
            String recognitionMode,
            JsonNode recognitionConfig,
            String targetType,
            JsonNode targetConfig,
            int priority,
            boolean enabled,
            boolean defaultRoute,
            java.time.OffsetDateTime createdAt,
            java.time.OffsetDateTime updatedAt) {
    }

    /**
     * 当前消息的最终路由决策。
     */
    public record IntentDecision(
            boolean matched,
            String intentCode,
            String method,
            String targetType,
            JsonNode targetConfig,
            boolean modelCalled) {

        /**
         * 兼容不需要声明模型调用事实的路由决策。
         *
         * @param matched 是否命中
         * @param intentCode 意图编码
         * @param method 识别方式
         * @param targetType 路由目标
         * @param targetConfig 目标配置
         */
        public IntentDecision(
                boolean matched,
                String intentCode,
                String method,
                String targetType,
                JsonNode targetConfig) {
            this(matched, intentCode, method, targetType, targetConfig, false);
        }

        /**
         * 创建未命中任何路由的决策。
         *
         * @return 空决策
         */
        public static IntentDecision none() {
            return new IntentDecision(
                    false,
                    null,
                    null,
                    null,
                    tools.jackson.databind.node.JsonNodeFactory.instance.objectNode(),
                    false);
        }

        /**
         * 创建未命中任何路由但保留模型调用事实的决策。
         *
         * @param modelCalled 是否调用了意图识别模型
         * @return 空决策
         */
        public static IntentDecision none(boolean modelCalled) {
            return new IntentDecision(
                    false,
                    null,
                    null,
                    null,
                    tools.jackson.databind.node.JsonNodeFactory.instance.objectNode(),
                    modelCalled);
        }
    }
}
