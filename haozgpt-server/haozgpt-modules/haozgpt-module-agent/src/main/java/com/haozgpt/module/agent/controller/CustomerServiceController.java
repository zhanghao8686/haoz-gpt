package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationDetail;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationPage;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationState;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.CustomerMessage;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ServiceRecord;
import com.haozgpt.module.agent.service.CustomerServiceService;
import com.haozgpt.module.agent.service.CustomerServiceService.CustomerServiceQuery;
import com.haozgpt.module.agent.service.CustomerServiceService.RecommendationDraft;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端人工客服会话接口。
 */
@Tag(name = "人工客服")
@Validated
@RestController
@RequestMapping("/api/admin/v1/customer-service/conversations")
public class CustomerServiceController {

    private final CustomerServiceService service;

    /**
     * 创建人工客服管理接口。
     *
     * @param service 人工客服服务
     */
    public CustomerServiceController(CustomerServiceService service) {
        this.service = service;
    }

    /**
     * 分页查询等待或已接管的客服会话。
     *
     * @param page 页码
     * @param size 每页数量
     * @param status 可选客服状态
     * @param assignedUserId 可选处理人主键
     * @return 客服会话分页
     */
    @Operation(summary = "分页查询客服会话")
    @GetMapping
    public ConversationPage list(
            @RequestParam(name = "page", defaultValue = "1")
            @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "status", required = false)
            String status,
            @RequestParam(name = "assignedUserId", required = false)
            @Positive Long assignedUserId) {
        return service.list(new CustomerServiceQuery(
                page,
                size,
                status,
                assignedUserId));
    }

    /**
     * 查询客服会话详情和服务时间线。
     *
     * @param conversationId 会话主键
     * @return 客服会话详情
     */
    @Operation(summary = "查询客服会话详情")
    @GetMapping("/{conversationId}")
    public ConversationDetail detail(
            @PathVariable("conversationId") @Positive long conversationId) {
        return service.detail(conversationId);
    }

    /**
     * 当前管理员接管等待中的客服会话。
     *
     * @param conversationId 会话主键
     * @return 接管后的会话
     */
    @Operation(summary = "接管客服会话")
    @PostMapping("/{conversationId}/claim")
    public ConversationState claim(
            @PathVariable("conversationId") @Positive long conversationId) {
        return service.claim(conversationId);
    }

    /**
     * 当前处理人释放会话并恢复机器人。
     *
     * @param conversationId 会话主键
     * @return 释放后的会话
     */
    @Operation(summary = "释放客服会话")
    @PostMapping("/{conversationId}/release")
    public ConversationState release(
            @PathVariable("conversationId") @Positive long conversationId) {
        return service.release(conversationId);
    }

    /**
     * 结束人工客服会话。
     *
     * @param conversationId 会话主键
     * @return 结束后的会话
     */
    @Operation(summary = "结束客服会话")
    @PostMapping("/{conversationId}/end")
    public ConversationState end(
            @PathVariable("conversationId") @Positive long conversationId) {
        return service.end(conversationId);
    }

    /**
     * 追加客服备注。
     *
     * @param conversationId 会话主键
     * @param request 备注请求
     * @return 新客服记录
     */
    @Operation(summary = "添加客服备注")
    @PostMapping("/{conversationId}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    public ServiceRecord addNote(
            @PathVariable("conversationId") @Positive long conversationId,
            @Valid @RequestBody NoteRequest request) {
        return service.addNote(conversationId, request.note());
    }

    /**
     * 发送人工客服消息。
     *
     * @param conversationId 会话主键
     * @param request 消息请求
     * @return 新人工消息
     */
    @Operation(summary = "发送人工客服消息")
    @PostMapping("/{conversationId}/messages")
    @ResponseStatus(HttpStatus.CREATED)
    public CustomerMessage sendMessage(
            @PathVariable("conversationId") @Positive long conversationId,
            @Valid @RequestBody MessageRequest request) {
        return service.sendMessage(conversationId, request.content());
    }

    /**
     * 生成推荐回答草稿。
     *
     * @param conversationId 会话主键
     * @return 推荐回答草稿
     */
    @Operation(summary = "生成推荐回答草稿")
    @PostMapping("/{conversationId}/recommendations")
    @ResponseStatus(HttpStatus.CREATED)
    public RecommendationDraft recommend(
            @PathVariable("conversationId") @Positive long conversationId) {
        return service.recommend(conversationId);
    }

    @Schema(name = "CustomerServiceNoteRequest")
    public record NoteRequest(
            @NotBlank @Size(max = 20000) String note) {
    }

    @Schema(name = "CustomerServiceMessageRequest")
    public record MessageRequest(
            @NotBlank @Size(max = 20000) String content) {
    }
}
