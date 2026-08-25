package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.service.OpenApiKeyService;
import com.haozgpt.module.system.service.OpenApiKeyService.ApiKeyCommand;
import com.haozgpt.module.system.service.OpenApiKeyService.ApiKeyPage;
import com.haozgpt.module.system.service.OpenApiKeyService.ApiKeyView;
import com.haozgpt.module.system.service.OpenApiKeyService.CreatedApiKeyView;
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
import java.time.OffsetDateTime;
import java.util.List;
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

@Tag(name = "开放平台 API Key")
@RestController
@RequestMapping("/api/admin/v1/open-platform/api-keys")
public class OpenApiKeyController {

    private final OpenApiKeyService service;

    /**
     * 创建平台 API Key 管理接口。
     *
     * @param service Key 服务
     */
    public OpenApiKeyController(OpenApiKeyService service) {
        this.service = service;
    }

    /**
     * 分页查询平台 API Key。
     *
     * @param page 页码
     * @param size 每页数量
     * @param keyword 名称关键字
     * @param status Key 状态
     * @return Key 分页
     */
    @Operation(summary = "分页查询平台 API Key")
    @GetMapping
    public ApiKeyPage list(
            @RequestParam(name = "page", defaultValue = "1")
            @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "keyword", required = false)
            String keyword,
            @RequestParam(name = "status", required = false)
            String status) {
        return service.list(page, size, keyword, status);
    }

    /**
     * 查询平台 API Key 详情。
     *
     * @param apiKeyId Key 主键
     * @return Key 详情
     */
    @Operation(summary = "查询平台 API Key")
    @GetMapping("/{apiKeyId}")
    public ApiKeyView get(@PathVariable("apiKeyId") long apiKeyId) {
        return service.get(apiKeyId);
    }

    /**
     * 创建平台 API Key。
     *
     * @param request Key 配置
     * @return 仅本次包含 Key 明文的创建结果
     */
    @Operation(summary = "创建平台 API Key")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedApiKeyView create(
            @Valid @RequestBody ApiKeyRequest request) {
        return service.create(request.toCommand());
    }

    /**
     * 更新平台 API Key 配置。
     *
     * @param apiKeyId Key 主键
     * @param request Key 配置
     * @return 更新后的 Key
     */
    @Operation(summary = "更新平台 API Key")
    @PutMapping("/{apiKeyId}")
    public ApiKeyView update(
            @PathVariable("apiKeyId") long apiKeyId,
            @Valid @RequestBody ApiKeyRequest request) {
        return service.update(apiKeyId, request.toCommand());
    }

    /**
     * 重置平台 API Key。
     *
     * @param apiKeyId Key 主键
     * @return 仅本次包含新明文的重置结果
     */
    @Operation(summary = "重置平台 API Key")
    @PostMapping("/{apiKeyId}/reset")
    public CreatedApiKeyView reset(
            @PathVariable("apiKeyId") long apiKeyId) {
        return service.reset(apiKeyId);
    }

    /**
     * 撤销平台 API Key。
     *
     * @param apiKeyId Key 主键
     */
    @Operation(summary = "撤销平台 API Key")
    @DeleteMapping("/{apiKeyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable("apiKeyId") long apiKeyId) {
        service.revoke(apiKeyId);
    }

    @Schema(name = "OpenApiKeyRequest")
    public record ApiKeyRequest(
            @NotBlank @Size(max = 100) String name,
            @NotEmpty Set<@NotNull OpenApiScope> scopes,
            @NotNull Set<@Positive Long> agentIds,
            @NotNull Set<@Positive Long> knowledgeBaseIds,
            @Positive Integer rateLimitPerMinute,
            @Positive Integer dailyQuota,
            @NotNull List<@NotBlank @Size(max = 64) String> ipAllowlist,
            OffsetDateTime expiresAt,
            @NotBlank String status) {

        /**
         * 转换为平台 Key 服务命令。
         *
         * @return Key 命令
         */
        public ApiKeyCommand toCommand() {
            return new ApiKeyCommand(
                    name,
                    scopes,
                    agentIds,
                    knowledgeBaseIds,
                    rateLimitPerMinute,
                    dailyQuota,
                    ipAllowlist,
                    expiresAt,
                    status);
        }
    }
}
