package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiResourceType;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.service.WebhookService;
import com.haozgpt.module.system.service.WebhookService.WebhookDeliveryPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "开放 Webhook")
@RestController
@RequestMapping("/api/open/v1/webhooks")
public class OpenWebhookController {

    private final WebhookService service;
    private final OpenApiAuthorizationApi authorizationApi;

    /**
     * 创建开放 Webhook 查询接口。
     *
     * @param service Webhook 服务
     * @param authorizationApi 开放授权 API
     */
    public OpenWebhookController(
            WebhookService service,
            OpenApiAuthorizationApi authorizationApi) {
        this.service = service;
        this.authorizationApi = authorizationApi;
    }

    /**
     * 查询当前平台 Key 的 Webhook 投递。
     *
     * @param page 页码
     * @param size 每页数量
     * @param subscriptionId 可选订阅主键
     * @param status 可选投递状态
     * @param request 当前请求
     * @return Webhook 投递分页
     */
    @Operation(summary = "查询当前 Key 的 Webhook 投递")
    @GetMapping("/deliveries")
    public WebhookDeliveryPage listDeliveries(
            @RequestParam(name = "page", defaultValue = "1")
            @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "subscriptionId", required = false)
            @Positive Long subscriptionId,
            @RequestParam(name = "status", required = false)
            String status,
            HttpServletRequest request) {
        long apiKeyId = authorizationApi.authorize(
                        request,
                        OpenApiScope.WEBHOOK_READ,
                        OpenApiResourceType.NONE,
                        null)
                .apiKeyId();
        return service.listDeliveries(
                page,
                size,
                apiKeyId,
                subscriptionId,
                status);
    }
}
