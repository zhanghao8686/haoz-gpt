package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.AgentRunService;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;

@Tag(name = "Agent 调试运行")
@RestController
@RequestMapping("/api/admin/v1/agents")
public class AgentRunController {

    private final AgentRunService agentRunService;

    /**
     * 创建 Agent 调试接口。
     *
     * @param agentRunService Agent 运行服务
     */
    public AgentRunController(AgentRunService agentRunService) {
        this.agentRunService = agentRunService;
    }

    /**
     * 校验并调试当前工作流草稿，返回结构化 SSE 事件。
     *
     * @param agentId Agent 主键
     * @param request 调试请求
     * @param requestId 可选请求标识
     * @return SSE 事件流
     */
    @Operation(summary = "调试当前 Agent 工作流草稿")
    @ApiResponse(
            responseCode = "200",
            description = "工作流运行事件流",
            content = @Content(
                    mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                    schema = @Schema(implementation = AgentRunEventSchema.class)))
    @PostMapping(
            path = "/{agentId}/debug-runs",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter startDebugRun(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody DebugRunRequest request,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId) {
        return agentRunService.startDebugRun(
                agentId,
                request.message(),
                request.sessionId(),
                HaozGptRequestIdFilter.currentRequestId(requestId));
    }

    @Schema(name = "AgentDebugRunRequest")
    public record DebugRunRequest(
            @NotBlank @Size(max = 20000) String message,
            @Size(max = 128) String sessionId) {
    }

    @Schema(
            name = "AgentRunEvent",
            description = "事件类型包括 run_started、node_started、node_output、"
                    + "text_delta、citation、node_failed、run_completed 和 run_failed")
    public record AgentRunEventSchema(
            String eventType,
            Long runId,
            String agentType,
            Long definitionVersion,
            Long workflowVersion,
            Instant startedAt,
            String nodeId,
            String nodeType,
            JsonNode output,
            String text,
            JsonNode citation,
            String errorType,
            String message,
            Long durationMs,
            String requestId) {
    }
}
