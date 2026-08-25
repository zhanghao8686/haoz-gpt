package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.IntentRoutingService;
import com.haozgpt.module.agent.service.IntentRoutingService.IntentRouteCommand;
import com.haozgpt.module.agent.service.IntentRoutingService.IntentRouteView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * 对话 Agent 意图路由管理接口。
 */
@Tag(name = "Agent 意图路由")
@RestController
@RequestMapping("/api/admin/v1/agents/{agentId}/intent-routes")
public class IntentRouteController {

    private final IntentRoutingService service;

    /**
     * 创建意图路由管理接口。
     *
     * @param service 意图路由服务
     */
    public IntentRouteController(IntentRoutingService service) {
        this.service = service;
    }

    /**
     * 查询 Agent 的全部意图路由。
     *
     * @param agentId Agent 主键
     * @return 路由列表
     */
    @Operation(summary = "查询意图路由")
    @GetMapping
    public List<IntentRouteView> list(@PathVariable("agentId") long agentId) {
        return service.list(agentId);
    }

    /**
     * 创建意图路由。
     *
     * @param agentId Agent 主键
     * @param request 路由配置
     * @return 新路由
     */
    @Operation(summary = "创建意图路由")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public IntentRouteView create(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody IntentRouteRequest request) {
        return service.create(agentId, request.toCommand());
    }

    /**
     * 更新意图路由。
     *
     * @param agentId Agent 主键
     * @param routeId 路由主键
     * @param request 路由配置
     * @return 更新后的路由
     */
    @Operation(summary = "更新意图路由")
    @PutMapping("/{routeId}")
    public IntentRouteView update(
            @PathVariable("agentId") long agentId,
            @PathVariable("routeId") long routeId,
            @Valid @RequestBody IntentRouteRequest request) {
        return service.update(agentId, routeId, request.toCommand());
    }

    /**
     * 删除意图路由。
     *
     * @param agentId Agent 主键
     * @param routeId 路由主键
     */
    @Operation(summary = "删除意图路由")
    @DeleteMapping("/{routeId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable("agentId") long agentId,
            @PathVariable("routeId") long routeId) {
        service.delete(agentId, routeId);
    }

    /**
     * 意图路由管理请求。
     */
    @Schema(name = "IntentRouteRequest")
    public record IntentRouteRequest(
            @NotBlank @Size(max = 64) String intentCode,
            @NotBlank @Size(max = 100) String name,
            @Size(max = 500) String description,
            @NotBlank String recognitionMode,
            @NotNull JsonNode recognitionConfig,
            @NotBlank String targetType,
            @NotNull JsonNode targetConfig,
            int priority,
            boolean enabled,
            boolean defaultRoute) {

        /**
         * 转换为服务命令。
         *
         * @return 路由命令
         */
        public IntentRouteCommand toCommand() {
            return new IntentRouteCommand(
                    intentCode,
                    name,
                    description,
                    recognitionMode,
                    recognitionConfig,
                    targetType,
                    targetConfig,
                    priority,
                    enabled,
                    defaultRoute);
        }
    }
}
