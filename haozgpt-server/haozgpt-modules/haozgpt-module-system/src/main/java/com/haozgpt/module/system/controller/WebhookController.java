package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.service.WebhookService;
import com.haozgpt.module.system.service.WebhookService.CreatedWebhookView;
import com.haozgpt.module.system.service.WebhookService.WebhookCommand;
import com.haozgpt.module.system.service.WebhookService.WebhookDeliveryPage;
import com.haozgpt.module.system.service.WebhookService.WebhookDeliveryView;
import com.haozgpt.module.system.service.WebhookService.WebhookPage;
import com.haozgpt.module.system.service.WebhookService.WebhookView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "开放平台 Webhook")
@RestController
@RequestMapping("/api/admin/v1/open-platform/webhooks")
public class WebhookController {

    private final WebhookService service;

    /**
     * 创建 Webhook 管理接口。
     *
     * @param service Webhook 服务
     */
    public WebhookController(WebhookService service) {
        this.service = service;
    }

    /**
     * 分页查询 Webhook 订阅。
     *
     * @param page 页码
     * @param size 每页数量
     * @param apiKeyId 可选平台 Key 主键
     * @param status 可选状态
     * @return Webhook 订阅分页
     */
    @Operation(summary = "分页查询 Webhook 订阅")
    @GetMapping
    public WebhookPage list(
            @RequestParam(name = "page", defaultValue = "1")
            @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "apiKeyId", required = false)
            @Positive Long apiKeyId,
            @RequestParam(name = "status", required = false)
            String status) {
        return service.list(page, size, apiKeyId, status);
    }

    /**
     * 创建 Webhook 订阅。
     *
     * @param request 订阅配置
     * @return 一次性包含签名密钥的创建结果
     */
    @Operation(summary = "创建 Webhook 订阅")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedWebhookView create(
            @Valid @RequestBody WebhookRequest request) {
        return service.create(request.toCommand());
    }

    /**
     * 更新 Webhook 订阅。
     *
     * @param subscriptionId 订阅主键
     * @param request 订阅配置
     * @return 更新后的订阅
     */
    @Operation(summary = "更新 Webhook 订阅")
    @PutMapping("/{subscriptionId}")
    public WebhookView update(
            @PathVariable("subscriptionId")
            @Positive long subscriptionId,
            @Valid @RequestBody WebhookRequest request) {
        return service.update(
                subscriptionId,
                request.toCommand());
    }

    /**
     * 删除没有投递历史的 Webhook 订阅。
     *
     * @param subscriptionId 订阅主键
     */
    @Operation(summary = "删除 Webhook 订阅")
    @DeleteMapping("/{subscriptionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable("subscriptionId")
            @Positive long subscriptionId) {
        service.delete(subscriptionId);
    }

    /**
     * 发送 Webhook 测试事件。
     *
     * @param subscriptionId 订阅主键
     * @return 测试投递
     */
    @Operation(summary = "发送 Webhook 测试事件")
    @PostMapping("/{subscriptionId}/test")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public WebhookDeliveryView enqueueTest(
            @PathVariable("subscriptionId")
            @Positive long subscriptionId) {
        return service.enqueueTest(subscriptionId);
    }

    /**
     * 分页查询 Webhook 投递记录。
     *
     * @param page 页码
     * @param size 每页数量
     * @param apiKeyId 可选平台 Key 主键
     * @param subscriptionId 可选订阅主键
     * @param status 可选投递状态
     * @return Webhook 投递分页
     */
    @Operation(summary = "分页查询 Webhook 投递")
    @GetMapping("/deliveries")
    public WebhookDeliveryPage listDeliveries(
            @RequestParam(name = "page", defaultValue = "1")
            @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "apiKeyId", required = false)
            @Positive Long apiKeyId,
            @RequestParam(name = "subscriptionId", required = false)
            @Positive Long subscriptionId,
            @RequestParam(name = "status", required = false)
            String status) {
        return service.listDeliveries(
                page,
                size,
                apiKeyId,
                subscriptionId,
                status);
    }

    /**
     * 手工重试一条失败的 Webhook 投递。
     *
     * @param deliveryId 投递主键
     * @return 重置后的投递
     */
    @Operation(summary = "重试失败的 Webhook 投递")
    @PostMapping("/deliveries/{deliveryId}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public WebhookDeliveryView retryDelivery(
            @PathVariable("deliveryId")
            @Positive long deliveryId) {
        return service.retryDelivery(deliveryId);
    }

    @Schema(name = "WebhookRequest")
    public record WebhookRequest(
            @Positive long apiKeyId,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(max = 2000) String callbackUrl,
            @NotEmpty Set<
                    @NotBlank @Size(max = 64) String> eventTypes,
            @NotEmpty Set<
                    @NotBlank @Size(max = 253) String> allowedHosts,
            @NotNull String status) {

        /**
         * 转换为 Webhook 服务命令。
         *
         * @return Webhook 命令
         */
        public WebhookCommand toCommand() {
            return new WebhookCommand(
                    apiKeyId,
                    name,
                    callbackUrl,
                    eventTypes,
                    allowedHosts,
                    status);
        }
    }
}
