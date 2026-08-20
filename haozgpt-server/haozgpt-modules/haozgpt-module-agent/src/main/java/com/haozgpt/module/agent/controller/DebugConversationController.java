package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.DebugConversationService;
import com.haozgpt.module.agent.service.DebugConversationService.DebugConversationDetail;
import com.haozgpt.module.agent.service.DebugConversationService.DebugConversationSummary;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 对话 Agent 持久化调试会话接口。
 */
@Tag(name = "Agent 调试会话")
@RestController
@RequestMapping("/api/admin/v1/agents/{agentId}/debug-conversations")
public class DebugConversationController {

    private final DebugConversationService conversationService;

    /**
     * 创建调试会话控制器。
     *
     * @param conversationService 调试会话服务
     */
    public DebugConversationController(
            DebugConversationService conversationService) {
        this.conversationService = conversationService;
    }

    /**
     * 创建当前草稿的调试会话。
     *
     * @param agentId Agent 主键
     * @return 调试会话摘要
     */
    @Operation(summary = "创建调试会话")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DebugConversationSummary create(
            @PathVariable("agentId") long agentId) {
        return conversationService.create(agentId);
    }

    /**
     * 恢复当前管理员拥有的调试会话。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @return 调试会话详情
     */
    @Operation(summary = "恢复调试会话")
    @GetMapping("/{conversationId}")
    public DebugConversationDetail get(
            @PathVariable("agentId") long agentId,
            @PathVariable("conversationId") long conversationId) {
        return conversationService.get(agentId, conversationId);
    }

    /**
     * 删除当前管理员拥有的调试会话。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     */
    @Operation(summary = "重置调试会话")
    @DeleteMapping("/{conversationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable("agentId") long agentId,
            @PathVariable("conversationId") long conversationId) {
        conversationService.delete(agentId, conversationId);
    }

    /**
     * 使用最新草稿运行调试会话并返回 SSE。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param request 调试请求
     * @param requestId 请求标识
     * @return SSE 事件流
     */
    @Operation(summary = "运行调试会话")
    @ApiResponse(
            responseCode = "200",
            description = "调试运行事件流",
            content = @Content(
                    mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                    schema = @Schema(
                            implementation =
                                    AgentRunController.AgentRunEventSchema.class)))
    @PostMapping(
            path = "/{conversationId}/runs",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter startRun(
            @PathVariable("agentId") long agentId,
            @PathVariable("conversationId") long conversationId,
            @Valid @RequestBody DebugRunRequest request,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId) {
        return conversationService.startRun(
                agentId,
                conversationId,
                request.message(),
                HaozGptRequestIdFilter.currentRequestId(requestId));
    }

    /**
     * 调试会话运行请求。
     *
     * @param message 用户消息
     */
    @Schema(name = "DebugConversationRunRequest")
    public record DebugRunRequest(
            @NotBlank @Size(max = 20000) String message) {
    }
}
