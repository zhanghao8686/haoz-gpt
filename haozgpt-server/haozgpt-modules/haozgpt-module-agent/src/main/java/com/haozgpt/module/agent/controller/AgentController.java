package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.AgentDraftService;
import com.haozgpt.module.agent.service.AgentDraftService.AgentDraftCommand;
import com.haozgpt.module.agent.service.AgentDraftService.AgentDraftPage;
import com.haozgpt.module.agent.service.AgentDraftService.AgentDraftQuery;
import com.haozgpt.module.agent.service.AgentDraftService.AgentDraftView;
import com.haozgpt.module.agent.service.AgentDraftService.WorkflowDraftView;
import com.haozgpt.module.agent.service.AgentType;
import com.haozgpt.module.agent.service.ConversationAgentDraftService;
import com.haozgpt.module.agent.service.ConversationAgentDraftService.ConversationAgentDraftCommand;
import com.haozgpt.module.agent.service.ConversationAgentDraftService.ConversationAgentDraftView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@Tag(name = "Agent 草稿")
@RestController
@RequestMapping("/api/admin/v1/agents")
public class AgentController {

    private final AgentDraftService agentDraftService;
    private final ConversationAgentDraftService conversationAgentDraftService;

    /**
     * 创建 Agent 管理接口。
     *
     * @param agentDraftService Agent 草稿服务
     */
    public AgentController(
            AgentDraftService agentDraftService,
            ConversationAgentDraftService conversationAgentDraftService) {
        this.agentDraftService = agentDraftService;
        this.conversationAgentDraftService = conversationAgentDraftService;
    }

    /**
     * 分页查询 Agent 草稿。
     *
     * @param page 页码
     * @param size 每页数量
     * @param keyword 名称关键字
     * @param agentType Agent 类型
     * @param enabled 启停状态
     * @param status 归档状态
     * @param updatedFrom 更新时间开始值
     * @param updatedTo 更新时间结束值
     * @return Agent 草稿分页
     */
    @Operation(summary = "查询 Agent 草稿")
    @GetMapping
    public AgentDraftPage listAgents(
            @RequestParam(name = "page", defaultValue = "1") @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "agentType", required = false) AgentType agentType,
            @RequestParam(name = "enabled", required = false) Boolean enabled,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "updatedFrom", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            OffsetDateTime updatedFrom,
            @RequestParam(name = "updatedTo", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            OffsetDateTime updatedTo) {
        return agentDraftService.list(new AgentDraftQuery(
                page,
                size,
                keyword,
                agentType,
                enabled,
                status,
                updatedFrom,
                updatedTo));
    }

    /**
     * 查询一个 Agent 草稿和最新工作流。
     *
     * @param agentId Agent 主键
     * @return Agent 草稿
     */
    @Operation(summary = "查询 Agent 草稿详情")
    @GetMapping("/{agentId}")
    public AgentDraftView getAgent(@PathVariable("agentId") long agentId) {
        return agentDraftService.get(agentId);
    }

    /**
     * 创建最小 Agent 草稿。
     *
     * @param request Agent 配置
     * @return 新 Agent 草稿
     */
    @Operation(summary = "创建 Agent 草稿")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AgentDraftView createAgent(@Valid @RequestBody AgentCreateRequest request) {
        return agentDraftService.create(request.toCommand());
    }

    /**
     * 更新 Agent 草稿基础配置。
     *
     * @param agentId Agent 主键
     * @param request Agent 配置
     * @return 更新后的 Agent 草稿
     */
    @Operation(summary = "更新 Agent 草稿")
    @PutMapping("/{agentId}")
    public AgentDraftView updateAgent(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody AgentDraftRequest request) {
        return agentDraftService.update(agentId, request.toCommand());
    }

    /**
     * 更新 Agent 是否允许创建新运行。
     *
     * @param agentId Agent 主键
     * @param request 启停配置
     * @return 更新后的 Agent
     */
    @Operation(summary = "启用或停用 Agent")
    @PutMapping("/{agentId}/enabled")
    public AgentDraftView updateAgentEnabled(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody AgentEnabledRequest request) {
        return agentDraftService.updateEnabled(agentId, request.enabled());
    }

    /**
     * 归档一个已经下线的 Agent。
     *
     * @param agentId Agent 主键
     */
    @Operation(summary = "归档 Agent")
    @DeleteMapping("/{agentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void archiveAgent(@PathVariable("agentId") long agentId) {
        agentDraftService.archive(agentId);
    }

    /**
     * 查询 Agent 最新工作流草稿。
     *
     * @param agentId Agent 主键
     * @return 最新工作流草稿
     */
    @Operation(summary = "查询最新工作流草稿")
    @GetMapping("/{agentId}/workflow-draft")
    public WorkflowDraftView getLatestWorkflow(
            @PathVariable("agentId") long agentId) {
        return agentDraftService.getLatestWorkflow(agentId);
    }

    /**
     * 查询对话 Agent 配置草稿。
     *
     * @param agentId Agent 主键
     * @return 对话 Agent 草稿
     */
    @Operation(summary = "查询对话 Agent 草稿")
    @GetMapping("/{agentId}/conversation-draft")
    public ConversationAgentDraftView getConversationDraft(
            @PathVariable("agentId") long agentId) {
        return conversationAgentDraftService.get(agentId);
    }

    /**
     * 保存对话 Agent 配置草稿。
     *
     * @param agentId Agent 主键
     * @param request 对话 Agent 配置
     * @return 保存后的对话 Agent 草稿
     */
    @Operation(summary = "保存对话 Agent 草稿")
    @PutMapping("/{agentId}/conversation-draft")
    public ConversationAgentDraftView updateConversationDraft(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody ConversationAgentDraftRequest request) {
        return conversationAgentDraftService.update(agentId, request.toCommand());
    }

    /**
     * 校验并保存新的工作流草稿版本。
     *
     * @param agentId Agent 主键
     * @param request 工作流 JSON
     * @return 新工作流草稿版本
     */
    @Operation(summary = "保存工作流草稿")
    @PostMapping("/{agentId}/workflow-drafts")
    @ResponseStatus(HttpStatus.CREATED)
    public WorkflowDraftView saveWorkflow(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody WorkflowDraftRequest request) {
        return agentDraftService.saveWorkflow(agentId, request.workflow());
    }

    @Schema(name = "AgentCreateRequest")
    public record AgentCreateRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 500) String description,
            @Positive long modelConfigId,
            @NotBlank String systemPrompt,
            @NotNull List<@Positive Long> knowledgeBaseIds,
            @NotNull AgentType agentType) {

        /**
         * 转换为 Agent 草稿命令。
         *
         * @return Agent 草稿命令
         */
        public AgentDraftCommand toCommand() {
            return new AgentDraftCommand(
                    name,
                    description,
                    modelConfigId,
                    systemPrompt,
                    knowledgeBaseIds,
                    agentType);
        }
    }

    @Schema(name = "AgentDraftRequest")
    public record AgentDraftRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 500) String description,
            @Positive long modelConfigId,
            @NotBlank String systemPrompt,
            @NotNull List<@Positive Long> knowledgeBaseIds,
            AgentType agentType) {

        /**
         * 转换为 Agent 草稿更新命令。
         *
         * @return Agent 草稿命令
         */
        public AgentDraftCommand toCommand() {
            return new AgentDraftCommand(
                    name,
                    description,
                    modelConfigId,
                    systemPrompt,
                    knowledgeBaseIds,
                    agentType);
        }
    }

    @Schema(name = "ConversationAgentDraftRequest")
    public record ConversationAgentDraftRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 500) String description,
            @Positive long modelConfigId,
            @NotBlank String systemPrompt,
            @NotNull List<@Positive Long> knowledgeBaseIds,
            @Size(max = 2000) String openingMessage,
            List<@NotBlank @Size(max = 200) String> suggestedQuestions,
            String retrievalMode,
            BigDecimal minimumRelevance,
            @Positive int citationTokenBudget,
            @Positive Long rerankModelConfigId,
            boolean queryOptimization,
            @Size(max = 16) String avatarStorageType,
            @Size(max = 128) String avatarBucket,
            @Size(max = 512) String avatarObjectKey,
            BigDecimal temperature,
            @Min(0) @Max(100) Integer contextMessageCount,
            @Min(1) @Max(100) Integer topK,
            String sortStrategy,
            List<@Valid KnowledgeBindingRequest> knowledgeBindings,
            Boolean intentRoutingEnabled,
            @Positive Long intentModelConfigId,
            String fallbackPolicy,
            @Size(max = 2000) String fallbackMessage) {

        /**
         * 转换对话 Agent 草稿服务命令。
         *
         * @return 对话 Agent 草稿命令
         */
        public ConversationAgentDraftCommand toCommand() {
            return new ConversationAgentDraftCommand(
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
                    knowledgeBindings == null
                            ? null
                            : knowledgeBindings.stream()
                                    .map(KnowledgeBindingRequest::toCommand)
                                    .toList(),
                    intentRoutingEnabled,
                    intentModelConfigId,
                    fallbackPolicy,
                    fallbackMessage);
        }
    }

    @Schema(name = "KnowledgeBindingRequest")
    public record KnowledgeBindingRequest(
            @Positive long knowledgeBaseId,
            boolean enabled,
            @jakarta.validation.constraints.DecimalMin(value = "0", inclusive = false)
            @jakarta.validation.constraints.DecimalMax("100")
            BigDecimal weight,
            int priority,
            JsonNode filterExpression) {

        /**
         * 转换为知识库绑定命令。
         *
         * @return 知识库绑定命令
         */
        public ConversationAgentDraftService.KnowledgeBindingCommand toCommand() {
            return new ConversationAgentDraftService.KnowledgeBindingCommand(
                    knowledgeBaseId,
                    enabled,
                    weight,
                    priority,
                    filterExpression);
        }
    }

    @Schema(name = "AgentEnabledRequest")
    public record AgentEnabledRequest(@NotNull Boolean enabled) {
    }

    @Schema(name = "WorkflowDraftRequest")
    public record WorkflowDraftRequest(@NotNull JsonNode workflow) {
    }
}
