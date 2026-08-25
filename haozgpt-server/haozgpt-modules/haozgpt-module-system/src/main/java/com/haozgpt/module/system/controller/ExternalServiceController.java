package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.repository.ExternalServiceConfigurationRepository.UsageImpact;
import com.haozgpt.module.system.service.ExternalServiceConfigurationService;
import com.haozgpt.module.system.service.ExternalServiceConfigurationService.ExternalServiceCommand;
import com.haozgpt.module.system.service.ExternalServiceConfigurationService.ExternalServiceTestView;
import com.haozgpt.module.system.service.ExternalServiceConfigurationService.ExternalServiceView;
import com.haozgpt.module.system.service.ExternalServiceConfigurationService.StatusUpdateView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * MinerU、ASR 和 TTS 外部服务配置管理接口。
 */
@Tag(name = "外部服务配置")
@RestController
@RequestMapping("/api/admin/v1/operations/external-services")
public class ExternalServiceController {

    private final ExternalServiceConfigurationService configurationService;
    private final CurrentAdministratorApi currentAdministratorApi;

    /**
     * 创建外部服务配置控制器。
     *
     * @param configurationService 外部服务配置服务
     * @param currentAdministratorApi 当前管理员接口
     */
    public ExternalServiceController(
            ExternalServiceConfigurationService configurationService,
            CurrentAdministratorApi currentAdministratorApi) {
        this.configurationService = configurationService;
        this.currentAdministratorApi = currentAdministratorApi;
    }

    /**
     * 查询外部服务配置。
     *
     * @param serviceType 可选服务类型
     * @return 脱敏配置
     */
    @Operation(summary = "查询外部服务配置")
    @GetMapping
    public List<ExternalServiceView> list(
            @RequestParam(name = "serviceType", required = false)
            String serviceType) {
        return configurationService.list(serviceType);
    }

    /**
     * 创建外部服务配置。
     *
     * @param request 配置请求
     * @return 已创建配置
     */
    @Operation(summary = "创建外部服务配置")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ExternalServiceView create(
            @Valid @RequestBody ExternalServiceWriteRequest request) {
        return configurationService.create(
                currentAdministratorApi.currentAdministratorId(),
                request.toCommand());
    }

    /**
     * 更新外部服务配置。
     *
     * @param configurationId 配置主键
     * @param request 配置请求
     * @return 已更新配置
     */
    @Operation(summary = "更新外部服务配置")
    @PutMapping("/{configurationId}")
    public ExternalServiceView update(
            @PathVariable("configurationId") long configurationId,
            @Valid @RequestBody ExternalServiceWriteRequest request) {
        return configurationService.update(configurationId, request.toCommand());
    }

    /**
     * 更新外部服务启停状态。
     *
     * @param configurationId 配置主键
     * @param request 状态请求
     * @return 状态和引用影响
     */
    @Operation(summary = "启用或停用外部服务")
    @PutMapping("/{configurationId}/status")
    public StatusUpdateView updateStatus(
            @PathVariable("configurationId") long configurationId,
            @Valid @RequestBody ExternalServiceStatusRequest request) {
        return configurationService.updateStatus(configurationId, request.status());
    }

    /**
     * 执行外部服务连接自检。
     *
     * @param configurationId 配置主键
     * @return 脱敏自检结果
     */
    @Operation(summary = "测试外部服务连接")
    @PostMapping("/{configurationId}/test")
    public ExternalServiceTestView test(
            @PathVariable("configurationId") long configurationId) {
        return configurationService.test(configurationId);
    }

    /**
     * 查询配置停用影响。
     *
     * @param configurationId 配置主键
     * @return 固定引用数量
     */
    @Operation(summary = "查询外部服务停用影响")
    @GetMapping("/{configurationId}/impact")
    public UsageImpact usageImpact(
            @PathVariable("configurationId") long configurationId) {
        return configurationService.usageImpact(configurationId);
    }

    @Schema(name = "ExternalServiceWriteRequest")
    public record ExternalServiceWriteRequest(
            @NotBlank @Size(max = 100) String name,
            @NotBlank String serviceType,
            @NotBlank @Size(max = 64) String providerCode,
            @NotBlank @Size(max = 2000) String baseUrl,
            @Size(max = 8192) String credential,
            @Min(1) int configSchemaVersion,
            Map<String, Object> config,
            String status) {

        /**
         * 转换为外部服务配置命令。
         *
         * @return 配置命令
         */
        public ExternalServiceCommand toCommand() {
            return new ExternalServiceCommand(
                    name,
                    serviceType,
                    providerCode,
                    baseUrl,
                    credential,
                    configSchemaVersion,
                    config,
                    status);
        }
    }

    @Schema(name = "ExternalServiceStatusRequest")
    public record ExternalServiceStatusRequest(
            @NotNull String status) {
    }
}
