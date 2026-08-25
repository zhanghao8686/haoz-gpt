package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.PortalConversationService;
import com.haozgpt.module.agent.service.PortalConversationService.PortalConversationDetail;
import com.haozgpt.module.agent.service.PortalConversationService.PortalConversationPage;
import com.haozgpt.module.agent.service.PortalConversationService.PortalConversationSummary;
import com.haozgpt.module.agent.service.PublicationService.PublicationView;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.io.InputStream;
import java.util.List;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Tag(name = "门户会话")
@Validated
@RestController
@RequestMapping("/api/admin/v1/portal")
public class PortalConversationController {

    private final PortalConversationService conversationService;

    /**
     * 创建门户会话接口。
     *
     * @param conversationService 门户会话服务
     */
    public PortalConversationController(
            PortalConversationService conversationService) {
        this.conversationService = conversationService;
    }

    /**
     * 查询门户可选择的当前发布 Agent。
     *
     * @return 当前发布 Agent
     */
    @Operation(summary = "查询门户可用 Agent")
    @GetMapping("/agents")
    public List<PublicationView> listPublishedAgents() {
        return conversationService.listPublishedAgents();
    }

    /**
     * 分页查询当前管理员的门户会话。
     *
     * @param page 页码
     * @param size 每页数量
     * @return 会话分页
     */
    @Operation(summary = "分页查询门户会话")
    @GetMapping("/conversations")
    public PortalConversationPage listConversations(
            @RequestParam(name = "page", defaultValue = "1") @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size) {
        return conversationService.list(page, size);
    }

    /**
     * 按 Agent 当前发布版本创建门户会话。
     *
     * @param request 创建请求
     * @return 新会话
     */
    @Operation(summary = "创建门户会话")
    @PostMapping("/conversations")
    @ResponseStatus(HttpStatus.CREATED)
    public PortalConversationSummary createConversation(
            @Valid @RequestBody CreateConversationRequest request) {
        return conversationService.create(request.agentId());
    }

    /**
     * 查询当前管理员拥有的门户会话和消息。
     *
     * @param conversationId 会话主键
     * @return 会话详情
     */
    @Operation(summary = "查询门户会话详情")
    @GetMapping("/conversations/{conversationId}")
    public PortalConversationDetail getConversation(
            @PathVariable("conversationId") long conversationId) {
        return conversationService.get(conversationId);
    }

    /**
     * 删除当前管理员拥有的门户会话。
     *
     * @param conversationId 会话主键
     */
    @Operation(summary = "删除门户会话")
    @DeleteMapping("/conversations/{conversationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteConversation(
            @PathVariable("conversationId") long conversationId) {
        conversationService.delete(conversationId);
    }

    /**
     * 使用会话固定发布版本发起运行。
     *
     * @param conversationId 会话主键
     * @param request 运行请求
     * @param requestId 可选请求标识
     * @return SSE 事件流
     */
    @Operation(summary = "运行门户会话")
    @ApiResponse(
            responseCode = "200",
            description = "已发布工作流运行事件流",
            content = @Content(
                    mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                    schema = @Schema(
                            implementation =
                                    AgentRunController.AgentRunEventSchema.class)))
    @PostMapping(
            path = "/conversations/{conversationId}/runs",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter startRun(
            @PathVariable("conversationId") long conversationId,
            @Valid @RequestBody PortalRunRequest request,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId) {
        return conversationService.startRun(
                conversationId,
                request.message(),
                HaozGptRequestIdFilter.currentRequestId(requestId));
    }

    /**
     * 上传语音、完成识别后使用转写文本发起运行。
     *
     * @param conversationId 会话主键
     * @param audioFile 上传音频
     * @param requestId 可选请求标识
     * @return SSE 事件流
     */
    @Operation(summary = "运行门户语音会话")
    @ApiResponse(
            responseCode = "200",
            description = "语音识别后的运行事件流",
            content = @Content(
                    mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                    schema = @Schema(
                            implementation =
                                    AgentRunController.AgentRunEventSchema.class)))
    @PostMapping(
            path = "/conversations/{conversationId}/voice-runs",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter startVoiceRun(
            @PathVariable("conversationId") long conversationId,
            @RequestPart("audio") MultipartFile audioFile,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId) {
        return conversationService.startVoiceRun(
                conversationId,
                audioFile,
                HaozGptRequestIdFilter.currentRequestId(requestId));
    }

    /**
     * 下载当前管理员拥有的门户语音附件。
     *
     * @param conversationId 会话主键
     * @param attachmentId 附件主键
     * @return 音频响应
     */
    @Operation(summary = "下载门户语音附件")
    @GetMapping(
            path = "/conversations/{conversationId}/attachments/{attachmentId}")
    public ResponseEntity<InputStreamResource> downloadAudioAttachment(
            @PathVariable("conversationId") long conversationId,
            @PathVariable("attachmentId") long attachmentId) {
        var audio = conversationService.openAudioAttachment(
                conversationId,
                attachmentId);
        InputStream inputStream = audio.inputStream();
        MediaType contentType;
        try {
            contentType = MediaType.parseMediaType(audio.contentType());
        } catch (IllegalArgumentException exception) {
            contentType = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(contentType)
                .contentLength(audio.contentSize())
                .body(new InputStreamResource(inputStream));
    }

    @Schema(name = "PortalConversationCreateRequest")
    public record CreateConversationRequest(@Positive long agentId) {
    }

    @Schema(name = "PortalRunRequest")
    public record PortalRunRequest(
            @NotBlank @Size(max = 20000) String message) {
    }
}
