package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.ChannelAccessGateway;
import com.haozgpt.module.agent.service.ChannelAccessGateway.CancellationView;
import com.haozgpt.module.agent.service.ChannelAccessGateway.ChannelAccessRequest;
import com.haozgpt.module.agent.service.ChannelAccessGateway.EmbedSessionView;
import com.haozgpt.module.agent.service.ChannelAccessGateway.PublicChannelView;
import com.haozgpt.module.agent.service.ChannelAccessGateway.PublicConversationView;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackCommand;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackView;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.net.URISyntaxException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Tag(name = "公开渠道咨询")
@RestController
public class PublicChannelController {

    public static final String SESSION_TOKEN_HEADER =
            "X-HaozGPT-Session-Token";
    public static final String PARENT_ORIGIN_HEADER =
            "X-HaozGPT-Parent-Origin";

    private final ChannelAccessGateway gateway;

    /**
     * 创建公开渠道接口。
     *
     * @param gateway 渠道访问网关
     */
    public PublicChannelController(ChannelAccessGateway gateway) {
        this.gateway = gateway;
    }

    /**
     * 查询公开渠道的安全展示配置。
     *
     * @param channelKey 渠道标识
     * @param servletRequest HTTP 请求
     * @return 公开配置
     */
    @Operation(summary = "查询公开渠道配置")
    @GetMapping("/api/public/v1/channels/{channelKey}")
    public PublicChannelView getConfiguration(
            @PathVariable("channelKey") String channelKey,
            HttpServletRequest servletRequest) {
        return gateway.getPublicConfiguration(
                channelKey,
                accessRequest(servletRequest, null));
    }

    /**
     * 创建匿名或轻量身份公开会话。
     *
     * @param channelKey 渠道标识
     * @param command 会话身份
     * @param servletRequest HTTP 请求
     * @return 新公开会话
     */
    @Operation(summary = "创建公开会话")
    @PostMapping("/api/public/v1/channels/{channelKey}/conversations")
    @ResponseStatus(HttpStatus.CREATED)
    public PublicConversationView createConversation(
            @PathVariable("channelKey") String channelKey,
            @Valid @RequestBody(required = false)
            PublicConversationRequest command,
            HttpServletRequest servletRequest) {
        PublicConversationRequest resolved = command == null
                ? new PublicConversationRequest(null, null)
                : command;
        return gateway.createConversation(
                channelKey,
                resolved.subjectKey(),
                resolved.subjectDisplayName(),
                accessRequest(servletRequest, null));
    }

    /**
     * 恢复当前访客拥有的公开会话。
     *
     * @param channelKey 渠道标识
     * @param conversationId 会话主键
     * @param sessionToken 会话令牌
     * @param servletRequest HTTP 请求
     * @return 公开会话详情
     */
    @Operation(summary = "恢复公开会话")
    @GetMapping(
            "/api/public/v1/channels/{channelKey}"
                    + "/conversations/{conversationId}")
    public PublicConversationView getConversation(
            @PathVariable("channelKey") String channelKey,
            @PathVariable("conversationId") long conversationId,
            @RequestHeader(SESSION_TOKEN_HEADER) String sessionToken,
            HttpServletRequest servletRequest) {
        return gateway.getConversation(
                channelKey,
                conversationId,
                sessionToken,
                accessRequest(servletRequest, null));
    }

    /**
     * 在当前公开会话中启动流式回答。
     *
     * @param channelKey 渠道标识
     * @param conversationId 会话主键
     * @param sessionToken 会话令牌
     * @param command 用户问题
     * @param requestId 请求标识
     * @param servletRequest HTTP 请求
     * @return SSE 事件流
     */
    @Operation(summary = "运行公开会话")
    @ApiResponse(
            responseCode = "200",
            description = "公开会话运行事件流",
            content = @Content(
                    mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                    schema = @Schema(
                            implementation =
                                    AgentRunController.AgentRunEventSchema.class)))
    @PostMapping(
            path = "/api/public/v1/channels/{channelKey}"
                    + "/conversations/{conversationId}/runs",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter startRun(
            @PathVariable("channelKey") String channelKey,
            @PathVariable("conversationId") long conversationId,
            @RequestHeader(SESSION_TOKEN_HEADER) String sessionToken,
            @Valid @RequestBody PublicRunRequest command,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId,
            HttpServletRequest servletRequest) {
        return gateway.startConversationRun(
                channelKey,
                conversationId,
                command.message(),
                sessionToken,
                HaozGptRequestIdFilter.currentRequestId(requestId),
                accessRequest(servletRequest, null));
    }

    /**
     * 请求停止当前公开会话的一次运行。
     *
     * @param channelKey 渠道标识
     * @param conversationId 会话主键
     * @param runId 运行主键
     * @param sessionToken 会话令牌
     * @param servletRequest HTTP 请求
     * @return 取消请求结果
     */
    @Operation(summary = "停止公开会话运行")
    @PostMapping(
            "/api/public/v1/channels/{channelKey}"
                    + "/conversations/{conversationId}/runs/{runId}/stop")
    public CancellationView stopRun(
            @PathVariable("channelKey") String channelKey,
            @PathVariable("conversationId") long conversationId,
            @PathVariable("runId") long runId,
            @RequestHeader(SESSION_TOKEN_HEADER) String sessionToken,
            HttpServletRequest servletRequest) {
        return gateway.stopConversationRun(
                channelKey,
                conversationId,
                runId,
                sessionToken,
                accessRequest(servletRequest, null));
    }

    /**
     * 重新生成指定助手消息对应的问题。
     *
     * @param channelKey 渠道标识
     * @param conversationId 会话主键
     * @param messageId 助手消息主键
     * @param sessionToken 会话令牌
     * @param requestId 请求标识
     * @param servletRequest HTTP 请求
     * @return SSE 事件流
     */
    @Operation(summary = "重新生成公开回答")
    @ApiResponse(
            responseCode = "200",
            description = "重新生成事件流",
            content = @Content(
                    mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                    schema = @Schema(
                            implementation =
                                    AgentRunController.AgentRunEventSchema.class)))
    @PostMapping(
            path = "/api/public/v1/channels/{channelKey}"
                    + "/conversations/{conversationId}"
                    + "/messages/{messageId}/regenerate",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter regenerate(
            @PathVariable("channelKey") String channelKey,
            @PathVariable("conversationId") long conversationId,
            @PathVariable("messageId") long messageId,
            @RequestHeader(SESSION_TOKEN_HEADER) String sessionToken,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId,
            HttpServletRequest servletRequest) {
        return gateway.regenerateConversationMessage(
                channelKey,
                conversationId,
                messageId,
                sessionToken,
                HaozGptRequestIdFilter.currentRequestId(requestId),
                accessRequest(servletRequest, null));
    }

    /**
     * 提交当前公开会话主体的助手消息反馈。
     *
     * @param messageId 助手消息主键
     * @param sessionToken 会话令牌
     * @param command 反馈内容
     * @param servletRequest HTTP 请求
     * @return 当前反馈
     */
    @Operation(summary = "提交公开消息反馈")
    @PutMapping("/api/public/v1/messages/{messageId}/feedback")
    public FeedbackView submitFeedback(
            @PathVariable("messageId") long messageId,
            @RequestHeader(SESSION_TOKEN_HEADER) String sessionToken,
            @Valid @RequestBody FeedbackCommand command,
            HttpServletRequest servletRequest) {
        return gateway.submitMessageFeedback(
                messageId,
                sessionToken,
                command,
                accessRequest(servletRequest, null));
    }

    /**
     * 初始化 Embed 渠道短期会话。
     *
     * @param channelKey 渠道标识
     * @param command 嵌入初始化参数
     * @param servletRequest HTTP 请求
     * @return Embed 会话
     */
    @Operation(summary = "初始化嵌入组件会话")
    @PostMapping("/api/public/v1/embed/{channelKey}/session")
    public ResponseEntity<EmbedSessionView> createEmbedSession(
            @PathVariable("channelKey") String channelKey,
            @Valid @RequestBody(required = false) EmbedSessionRequest command,
            HttpServletRequest servletRequest) {
        EmbedSessionRequest resolved = command == null
                ? new EmbedSessionRequest(null, null, null, null)
                : command;
        String browserOrigin = servletRequest.getHeader(HttpHeaders.ORIGIN);
        EmbedSessionView result = gateway.createEmbedSession(
                channelKey,
                resolved.subjectKey(),
                resolved.subjectDisplayName(),
                resolved.componentVersion(),
                accessRequest(servletRequest, resolved.parentOrigin()));
        ResponseEntity.BodyBuilder response = ResponseEntity.status(
                HttpStatus.CREATED);
        if (browserOrigin != null && !browserOrigin.isBlank()) {
            response.header(
                    HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN,
                    browserOrigin.trim());
            response.header(HttpHeaders.VARY, HttpHeaders.ORIGIN);
        }
        return response.body(result);
    }

    /**
     * 从 HTTP 请求提取公开渠道访问上下文。
     *
     * @param request HTTP 请求
     * @param requestedParentOrigin iframe 转发的父页面来源
     * @return 渠道访问上下文
     */
    private ChannelAccessRequest accessRequest(
            HttpServletRequest request,
            String requestedParentOrigin) {
        String parentOrigin = requestedParentOrigin;
        if (parentOrigin == null || parentOrigin.isBlank()) {
            parentOrigin = request.getHeader(PARENT_ORIGIN_HEADER);
        }
        String browserOrigin = request.getHeader(HttpHeaders.ORIGIN);
        String effectiveOrigin = isSameApplicationOrigin(
                request,
                browserOrigin)
                && parentOrigin != null
                && !parentOrigin.isBlank()
                        ? parentOrigin.trim()
                        : browserOrigin;
        return new ChannelAccessRequest(
                request.getRemoteAddr(),
                effectiveOrigin,
                null,
                null,
                null,
                false,
                null);
    }

    /**
     * 判断请求是否由当前 HaozGPT 页面发起。
     *
     * @param request HTTP 请求
     * @param origin 浏览器 Origin
     * @return 是否为同源请求
     */
    private boolean isSameApplicationOrigin(
            HttpServletRequest request,
            String origin) {
        if (origin == null || origin.isBlank()) {
            return "same-origin".equalsIgnoreCase(
                    request.getHeader("Sec-Fetch-Site"));
        }
        try {
            URI uri = new URI(origin.trim());
            int requestPort = request.getServerPort();
            int originPort = uri.getPort();
            if (originPort < 0) {
                originPort = "https".equalsIgnoreCase(uri.getScheme())
                        ? 443
                        : 80;
            }
            return uri.getHost() != null
                    && uri.getHost().equalsIgnoreCase(request.getServerName())
                    && originPort == requestPort;
        } catch (URISyntaxException exception) {
            return false;
        }
    }

    public record PublicConversationRequest(
            @Size(max = 128) String subjectKey,
            @Size(max = 100) String subjectDisplayName) {
    }

    public record PublicRunRequest(
            @NotBlank @Size(max = 20000) String message) {
    }

    public record EmbedSessionRequest(
            @Size(max = 128) String subjectKey,
            @Size(max = 100) String subjectDisplayName,
            @Size(max = 64) String componentVersion,
            @Size(max = 512) String parentOrigin) {
    }
}
