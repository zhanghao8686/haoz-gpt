package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.service.ModelConfigurationService;
import com.haozgpt.module.system.service.ModelConfigurationService.ModelCommand;
import com.haozgpt.module.system.service.ModelConfigurationService.ModelView;
import com.haozgpt.module.system.service.ModelConfigurationService.ProviderCommand;
import com.haozgpt.module.system.service.ModelConfigurationService.ProviderView;
import com.haozgpt.module.system.service.ModelConnectionTestService;
import com.haozgpt.module.system.service.ModelConnectionTestService.ConnectionTestResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "模型配置")
@RestController
@RequestMapping("/api/admin/v1")
public class ModelProviderController {

    private final ModelConfigurationService modelConfigurationService;
    private final ModelConnectionTestService modelConnectionTestService;

    /**
     * 创建模型供应商管理接口。
     *
     * @param modelConfigurationService 模型配置服务
     * @param modelConnectionTestService 模型连接测试服务
     */
    public ModelProviderController(
            ModelConfigurationService modelConfigurationService,
            ModelConnectionTestService modelConnectionTestService) {
        this.modelConfigurationService = modelConfigurationService;
        this.modelConnectionTestService = modelConnectionTestService;
    }

    /**
     * 查询全部模型供应商及其模型。
     *
     * @return 脱敏供应商列表
     */
    @Operation(summary = "查询模型供应商")
    @GetMapping("/model-providers")
    public List<ProviderView> listProviders() {
        return modelConfigurationService.listProviders();
    }

    /**
     * 创建模型供应商。
     *
     * @param request 供应商请求
     * @return 已创建供应商
     */
    @Operation(summary = "创建模型供应商")
    @PostMapping("/model-providers")
    @ResponseStatus(HttpStatus.CREATED)
    public ProviderView createProvider(@Valid @RequestBody ProviderWriteRequest request) {
        return modelConfigurationService.createProvider(request.toCommand());
    }

    /**
     * 更新模型供应商。
     *
     * @param providerId 供应商主键
     * @param request 供应商请求
     * @return 已更新供应商
     */
    @Operation(summary = "更新模型供应商")
    @PutMapping("/model-providers/{providerId}")
    public ProviderView updateProvider(
            @PathVariable("providerId") long providerId,
            @Valid @RequestBody ProviderWriteRequest request) {
        return modelConfigurationService.updateProvider(providerId, request.toCommand());
    }

    /**
     * 创建供应商下的模型配置。
     *
     * @param providerId 供应商主键
     * @param request 模型请求
     * @return 已创建模型
     */
    @Operation(summary = "创建模型配置")
    @PostMapping("/model-providers/{providerId}/models")
    @ResponseStatus(HttpStatus.CREATED)
    public ModelView createModel(
            @PathVariable("providerId") long providerId,
            @Valid @RequestBody ModelWriteRequest request) {
        return modelConfigurationService.createModel(providerId, request.toCommand());
    }

    /**
     * 更新模型配置。
     *
     * @param modelId 模型配置主键
     * @param request 模型请求
     * @return 已更新模型
     */
    @Operation(summary = "更新模型配置")
    @PutMapping("/model-configs/{modelId}")
    public ModelView updateModel(
            @PathVariable("modelId") long modelId,
            @Valid @RequestBody ModelWriteRequest request) {
        return modelConfigurationService.updateModel(modelId, request.toCommand());
    }

    /**
     * 测试模型配置声明的能力和连接状态。
     *
     * @param modelId 模型配置主键
     * @return 连接测试结果
     */
    @Operation(summary = "测试模型连接")
    @PostMapping("/model-configs/{modelId}/test")
    public ConnectionTestResult testModel(@PathVariable("modelId") long modelId) {
        return modelConnectionTestService.test(modelId);
    }

    @Schema(name = "ProviderWriteRequest")
    public record ProviderWriteRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull String providerType,
            @NotBlank @Size(max = 512) String baseUrl,
            @Size(max = 4096) String apiKey,
            Map<String, Object> extensionConfig,
            String status) {

        /**
         * 转换为供应商写入命令。
         *
         * @return 供应商命令
         */
        public ProviderCommand toCommand() {
            return new ProviderCommand(
                    name,
                    providerType,
                    baseUrl,
                    apiKey,
                    extensionConfig,
                    status);
        }
    }

    @Schema(name = "ModelWriteRequest")
    public record ModelWriteRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull String capability,
            @NotBlank @Size(max = 128) String modelName,
            @Positive Integer embeddingDimension,
            @Size(max = 512) String endpointOverride,
            String status) {

        /**
         * 转换为模型写入命令。
         *
         * @return 模型命令
         */
        public ModelCommand toCommand() {
            return new ModelCommand(
                    name,
                    capability,
                    modelName,
                    embeddingDimension,
                    endpointOverride,
                    status);
        }
    }
}
