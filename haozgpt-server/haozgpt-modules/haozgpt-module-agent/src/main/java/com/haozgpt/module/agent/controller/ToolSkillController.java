package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.ToolSkillService;
import com.haozgpt.module.agent.service.ToolSkillService.AgentCapabilityCommand;
import com.haozgpt.module.agent.service.ToolSkillService.AgentCapabilityView;
import com.haozgpt.module.agent.service.ToolSkillService.AgentToolBindingCommand;
import com.haozgpt.module.agent.service.ToolSkillService.SkillView;
import com.haozgpt.module.agent.service.ToolSkillService.SkillWriteCommand;
import com.haozgpt.module.agent.service.ToolSkillService.ToolView;
import com.haozgpt.module.agent.service.ToolSkillService.ToolWriteCommand;
import com.haozgpt.module.agent.tool.HttpToolExecutor.HttpToolResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@Tag(name = "Agent 工具与技能")
@RestController
@RequestMapping("/api/admin/v1")
public class ToolSkillController {

    private final ToolSkillService service;

    /**
     * 创建工具与技能管理接口。
     *
     * @param service 工具与技能服务
     */
    public ToolSkillController(ToolSkillService service) {
        this.service = service;
    }

    /**
     * 查询全部 HTTP 工具。
     *
     * @return 脱敏工具列表
     */
    @Operation(summary = "查询 HTTP 工具")
    @GetMapping("/tools")
    public List<ToolView> listTools() {
        return service.listTools();
    }

    /**
     * 创建受控 HTTP 工具。
     *
     * @param request 工具配置
     * @return 已创建工具
     */
    @Operation(summary = "创建 HTTP 工具")
    @PostMapping("/tools")
    @ResponseStatus(HttpStatus.CREATED)
    public ToolView createTool(@Valid @RequestBody ToolWriteRequest request) {
        return service.createTool(request.toCommand());
    }

    /**
     * 更新受控 HTTP 工具。
     *
     * @param toolId 工具主键
     * @param request 工具配置
     * @return 已更新工具
     */
    @Operation(summary = "更新 HTTP 工具")
    @PutMapping("/tools/{toolId}")
    public ToolView updateTool(
            @PathVariable("toolId") long toolId,
            @Valid @RequestBody ToolWriteRequest request) {
        return service.updateTool(toolId, request.toCommand());
    }

    /**
     * 使用空参数测试 HTTP 工具。
     *
     * @param toolId 工具主键
     * @return 受限工具输出
     */
    @Operation(summary = "测试 HTTP 工具")
    @PostMapping("/tools/{toolId}/test")
    public HttpToolResult testTool(@PathVariable("toolId") long toolId) {
        return service.testTool(toolId);
    }

    /**
     * 查询全部声明式技能。
     *
     * @return 技能列表
     */
    @Operation(summary = "查询声明式技能")
    @GetMapping("/skills")
    public List<SkillView> listSkills() {
        return service.listSkills();
    }

    /**
     * 导入声明式技能。
     *
     * @param request 技能配置
     * @return 已创建技能
     */
    @Operation(summary = "导入声明式技能")
    @PostMapping("/skills")
    @ResponseStatus(HttpStatus.CREATED)
    public SkillView createSkill(@Valid @RequestBody SkillWriteRequest request) {
        return service.createSkill(request.toCommand());
    }

    /**
     * 更新声明式技能。
     *
     * @param skillId 技能主键
     * @param request 技能配置
     * @return 已更新技能
     */
    @Operation(summary = "更新声明式技能")
    @PutMapping("/skills/{skillId}")
    public SkillView updateSkill(
            @PathVariable("skillId") long skillId,
            @Valid @RequestBody SkillWriteRequest request) {
        return service.updateSkill(skillId, request.toCommand());
    }

    /**
     * 查询 Agent 草稿工具和技能绑定。
     *
     * @param agentId Agent 主键
     * @return 能力绑定
     */
    @Operation(summary = "查询 Agent 工具和技能绑定")
    @GetMapping("/agents/{agentId}/capabilities")
    public AgentCapabilityView getAgentCapabilities(
            @PathVariable("agentId") long agentId) {
        return service.getAgentBindings(agentId);
    }

    /**
     * 替换 Agent 草稿工具和技能绑定。
     *
     * @param agentId Agent 主键
     * @param request 能力绑定
     * @return 更新后的绑定
     */
    @Operation(summary = "更新 Agent 工具和技能绑定")
    @PutMapping("/agents/{agentId}/capabilities")
    public AgentCapabilityView updateAgentCapabilities(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody AgentCapabilityRequest request) {
        return service.updateAgentBindings(agentId, request.toCommand());
    }

    @Schema(name = "ToolWriteRequest")
    public record ToolWriteRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 500) String description,
            String toolType,
            @Size(max = 64) String builtinCode,
            @Size(max = 100) String businessApiCode,
            String method,
            @Size(max = 2000) String urlTemplate,
            List<@NotBlank String> allowedHosts,
            Map<String, String> requestHeaders,
            JsonNode parameterSchema,
            JsonNode requestBodyTemplate,
            @Size(max = 500) String responseJsonPointer,
            @Positive int connectTimeoutMs,
            @Positive int readTimeoutMs,
            @Positive int maxResponseBytes,
            @Positive int maxOutputBytes,
            @Size(max = 100) String credentialHeader,
            @Size(max = 8192) String credential,
            JsonNode config,
            String riskLevel,
            String defaultConfirmationPolicy,
            String status) {

        /**
         * 转换为工具写入命令。
         *
         * @return 工具命令
         */
        public ToolWriteCommand toCommand() {
            return new ToolWriteCommand(
                    name,
                    description,
                    toolType,
                    builtinCode,
                    businessApiCode,
                    method,
                    urlTemplate,
                    allowedHosts,
                    requestHeaders,
                    parameterSchema,
                    requestBodyTemplate,
                    responseJsonPointer,
                    connectTimeoutMs,
                    readTimeoutMs,
                    maxResponseBytes,
                    maxOutputBytes,
                    credentialHeader,
                    credential,
                    config,
                    riskLevel,
                    defaultConfirmationPolicy,
                    status);
        }
    }

    @Schema(name = "SkillWriteRequest")
    public record SkillWriteRequest(@NotNull JsonNode manifest, String status) {

        /**
         * 转换为技能写入命令。
         *
         * @return 技能命令
         */
        public SkillWriteCommand toCommand() {
            return new SkillWriteCommand(manifest, status);
        }
    }

    @Schema(name = "AgentCapabilityRequest")
    public record AgentCapabilityRequest(
            List<@Positive Long> toolIds,
            List<@NotNull AgentToolBindingRequest> tools,
            @NotNull List<@Positive Long> skillIds) {

        /**
         * 转换为 Agent 能力绑定命令。
         *
         * @return 能力绑定命令
         */
        public AgentCapabilityCommand toCommand() {
            return new AgentCapabilityCommand(
                    toolIds,
                    tools == null
                            ? List.of()
                            : tools.stream().map(AgentToolBindingRequest::toCommand).toList(),
                    skillIds);
        }
    }

    @Schema(name = "AgentToolBindingRequest")
    public record AgentToolBindingRequest(
            @Positive long toolId,
            String confirmationPolicy,
            int toolOrder) {

        /**
         * 转换为 Agent 工具绑定命令。
         *
         * @return 工具绑定命令
         */
        public AgentToolBindingCommand toCommand() {
            return new AgentToolBindingCommand(
                    toolId,
                    confirmationPolicy,
                    toolOrder);
        }
    }
}
