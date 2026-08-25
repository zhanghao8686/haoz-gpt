package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.service.OpenApiAccessLogService;
import com.haozgpt.module.system.service.OpenApiAccessLogService.AccessLogPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "开放平台访问日志")
@RestController
@RequestMapping("/api/admin/v1/open-platform/access-logs")
public class OpenApiAccessLogController {

    private final OpenApiAccessLogService service;

    /**
     * 创建开放访问日志管理接口。
     *
     * @param service 开放访问日志服务
     */
    public OpenApiAccessLogController(
            OpenApiAccessLogService service) {
        this.service = service;
    }

    /**
     * 分页查询开放访问日志。
     *
     * @param page 页码
     * @param size 每页数量
     * @param requestId 可选请求标识
     * @param traceId 可选 Trace 标识
     * @param apiKeyId 可选平台 Key 主键
     * @param pathTemplate 可选接口路径模板
     * @param responseStatus 可选响应状态
     * @return 访问日志分页
     */
    @Operation(summary = "分页查询开放访问日志")
    @GetMapping
    public AccessLogPage list(
            @RequestParam(name = "page", defaultValue = "1")
            @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "requestId", required = false)
            String requestId,
            @RequestParam(name = "traceId", required = false)
            String traceId,
            @RequestParam(name = "apiKeyId", required = false)
            @Positive Long apiKeyId,
            @RequestParam(name = "pathTemplate", required = false)
            String pathTemplate,
            @RequestParam(name = "responseStatus", required = false)
            @Min(100) @Max(599) Integer responseStatus) {
        return service.list(
                page,
                size,
                requestId,
                traceId,
                apiKeyId,
                pathTemplate,
                responseStatus);
    }
}
