package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.repository.ToolCallRepository.ConfirmationResolution;
import com.haozgpt.module.agent.service.ToolCallService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开工具调用确认接口。
 */
@Tag(name = "公开工具调用确认")
@RestController
@RequestMapping("/api/public/v1/tool-calls")
public class ToolCallController {

    private final ToolCallService service;

    /**
     * 创建公开工具调用确认接口。
     *
     * @param service 工具调用服务
     */
    public ToolCallController(ToolCallService service) {
        this.service = service;
    }

    /**
     * 使用一次性凭证同意或拒绝工具调用。
     *
     * @param id 工具调用主键
     * @param request 确认请求
     * @return 确认处理结果
     */
    @Operation(summary = "确认公开工具调用")
    @PostMapping("/{id}/confirmation")
    public ConfirmationResolution confirm(
            @PathVariable("id") long id,
            @RequestBody ToolCallConfirmationRequest request) {
        return service.confirm(
                id,
                request.confirmationToken(),
                request.decision());
    }

    /**
     * 工具调用确认请求。
     *
     * @param confirmationToken 一次性确认凭证
     * @param decision 同意或拒绝决定
     */
    @Schema(name = "ToolCallConfirmationRequest")
    public record ToolCallConfirmationRequest(
            String confirmationToken,
            String decision) {
    }
}
