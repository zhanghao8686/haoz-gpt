package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.repository.ToolCallRepository.ToolCallAuditPage;
import com.haozgpt.module.agent.repository.ToolCallRepository.ToolCallAuditQuery;
import com.haozgpt.module.agent.service.ToolCallService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.OffsetDateTime;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端工具调用审计接口。
 */
@Tag(name = "工具调用审计")
@Validated
@RestController
@RequestMapping("/api/admin/v1/tool-calls")
public class ToolCallAuditController {

    private final ToolCallService service;

    /**
     * 创建管理端工具调用审计接口。
     *
     * @param service 工具调用服务
     */
    public ToolCallAuditController(ToolCallService service) {
        this.service = service;
    }

    /**
     * 分页查询工具调用审计。
     *
     * @param page 页码
     * @param size 每页数量
     * @param createdFrom 创建时间开始值
     * @param createdTo 创建时间结束值
     * @param agentId Agent 主键
     * @param toolId 工具主键
     * @param conversationId 会话主键
     * @param callStatus 调用状态
     * @param securityStatus 安全状态
     * @param httpStatus HTTP 状态
     * @return 工具调用审计分页
     */
    @Operation(summary = "查询工具调用审计")
    @GetMapping
    public ToolCallAuditPage list(
            @RequestParam(name = "page", defaultValue = "1") @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "createdFrom", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            OffsetDateTime createdFrom,
            @RequestParam(name = "createdTo", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            OffsetDateTime createdTo,
            @RequestParam(name = "agentId", required = false) Long agentId,
            @RequestParam(name = "toolId", required = false) Long toolId,
            @RequestParam(name = "conversationId", required = false) Long conversationId,
            @RequestParam(name = "callStatus", required = false) String callStatus,
            @RequestParam(name = "securityStatus", required = false) String securityStatus,
            @RequestParam(name = "httpStatus", required = false) Integer httpStatus) {
        return service.listAudit(new ToolCallAuditQuery(
                createdFrom,
                createdTo,
                agentId,
                toolId,
                conversationId,
                callStatus,
                securityStatus,
                httpStatus,
                (page - 1) * size,
                size));
    }
}
