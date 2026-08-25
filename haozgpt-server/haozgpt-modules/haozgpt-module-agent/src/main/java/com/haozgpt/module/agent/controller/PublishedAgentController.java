package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.AgentRunService;
import com.haozgpt.module.agent.service.ChannelAccessGateway;
import com.haozgpt.module.agent.service.ChannelAccessGateway.ChannelAccessRequest;
import com.haozgpt.module.agent.service.PublicationService;
import com.haozgpt.module.agent.service.PublicationService.PublicationView;
import com.haozgpt.module.agent.service.PublicationService.PublishedExecution;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiResourceType;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Tag(name = "已发布 Agent 调用")
@RestController
public class PublishedAgentController {

    private final PublicationService publicationService;
    private final AgentRunService agentRunService;
    private final ChannelAccessGateway channelAccessGateway;
    private final OpenApiAuthorizationApi openApiAuthorizationApi;

    /**
     * 创建已发布 Agent 调用接口。
     *
     * @param publicationService 发布服务
     * @param agentRunService 运行服务
     * @param channelAccessGateway 渠道访问网关
     * @param openApiAuthorizationApi 开放认证 API
     */
    public PublishedAgentController(
            PublicationService publicationService,
            AgentRunService agentRunService,
            ChannelAccessGateway channelAccessGateway,
            OpenApiAuthorizationApi openApiAuthorizationApi) {
        this.publicationService = publicationService;
        this.agentRunService = agentRunService;
        this.channelAccessGateway = channelAccessGateway;
        this.openApiAuthorizationApi = openApiAuthorizationApi;
    }

    /**
     * 匿名查询当前公开 Agent 信息。
     *
     * @param agentId Agent 主键
     * @param servletRequest HTTP 请求
     * @return 当前发布信息
     */
    @Operation(summary = "查询公开 Agent")
    @GetMapping("/api/public/v1/chat/{agentId}")
    public PublicationView getPublicAgent(
            @PathVariable("agentId") long agentId,
            HttpServletRequest servletRequest) {
        return channelAccessGateway.getLegacyPublication(
                agentId, accessRequest(servletRequest));
    }

    /**
     * 匿名运行当前公开 Agent。
     *
     * @param agentId Agent 主键
     * @param request 运行请求
     * @param requestId 可选请求标识
     * @param servletRequest HTTP 请求
     * @return SSE 事件流
     */
    @Operation(summary = "运行公开 Agent")
    @ApiResponse(
            responseCode = "200",
            description = "已发布工作流运行事件流",
            content = @Content(
                    mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                    schema = @Schema(implementation = AgentRunController.AgentRunEventSchema.class)))
    @PostMapping(
            path = "/api/public/v1/chat/{agentId}/runs",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter startPublicRun(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody PublishedRunRequest request,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId,
            HttpServletRequest servletRequest) {
        return channelAccessGateway.startLegacyRun(
                agentId,
                request.message(),
                request.sessionId(),
                resolveRequestId(requestId),
                accessRequest(servletRequest));
    }

    /**
     * 使用 Bearer Token 运行其授权的已发布 Agent。
     *
     * @param agentId Agent 主键
     * @param request 运行请求
     * @param requestId 可选请求标识
     * @param servletRequest HTTP 请求
     * @return SSE 事件流
     */
    @Operation(summary = "通过开放 API 运行 Agent")
    @ApiResponse(
            responseCode = "200",
            description = "已发布工作流运行事件流",
            content = @Content(
                    mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                    schema = @Schema(implementation = AgentRunController.AgentRunEventSchema.class)))
    @PostMapping(
            path = "/api/open/v1/agents/{agentId}/runs",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter startOpenApiRun(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody PublishedRunRequest request,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId,
            HttpServletRequest servletRequest) {
        openApiAuthorizationApi.authorize(
                servletRequest,
                OpenApiScope.AGENT_CHAT,
                OpenApiResourceType.AGENT,
                agentId);
        PublishedExecution execution = publicationService.resolvePublishedRun(agentId);
        return startPublishedRun(execution, request, resolveRequestId(requestId));
    }

    /**
     * 复用同一个发布快照运行入口。
     *
     * @param execution 发布执行数据
     * @param request 运行请求
     * @param requestId 请求标识
     * @return SSE 事件流
     */
    private SseEmitter startPublishedRun(
            PublishedExecution execution,
            PublishedRunRequest request,
            String requestId) {
        return agentRunService.startPublishedRun(
                execution.snapshot(),
                execution.versionNo(),
                request.message(),
                request.sessionId(),
                requestId);
    }

    /**
     * 使用客户端请求标识、请求上下文标识或随机值。
     *
     * @param requestId 客户端请求标识
     * @return 最终请求标识
     */
    private String resolveRequestId(String requestId) {
        return HaozGptRequestIdFilter.currentRequestId(requestId);
    }

    /**
     * 从 HTTP 请求提取公开渠道访问上下文。
     *
     * @param request HTTP 请求
     * @return 渠道访问上下文
     */
    private ChannelAccessRequest accessRequest(HttpServletRequest request) {
        return new ChannelAccessRequest(
                request.getRemoteAddr(),
                request.getHeader(HttpHeaders.ORIGIN),
                null,
                null,
                null,
                false,
                null);
    }

    @Schema(name = "PublishedAgentRunRequest")
    public record PublishedRunRequest(
            @NotBlank @Size(max = 20000) String message,
            @Size(max = 128) String sessionId) {
    }
}
