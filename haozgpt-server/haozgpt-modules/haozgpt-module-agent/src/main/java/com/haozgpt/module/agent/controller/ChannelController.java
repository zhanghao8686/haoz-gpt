package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.ChannelService;
import com.haozgpt.module.agent.service.ChannelService.ChannelCommand;
import com.haozgpt.module.agent.service.ChannelService.ChannelPage;
import com.haozgpt.module.agent.service.ChannelService.ChannelQuery;
import com.haozgpt.module.agent.service.ChannelService.ChannelView;
import com.haozgpt.module.agent.service.ChannelService.SelfCheckView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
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
import tools.jackson.databind.JsonNode;

@Tag(name = "Agent 渠道")
@RestController
@RequestMapping("/api/admin/v1/channels")
public class ChannelController {

    private final ChannelService service;

    /**
     * 创建渠道管理接口。
     *
     * @param service 渠道服务
     */
    public ChannelController(ChannelService service) {
        this.service = service;
    }

    /**
     * 分页查询渠道。
     *
     * @param page 页码
     * @param size 每页数量
     * @param keyword 名称关键字
     * @param agentId Agent 主键
     * @param channelType 渠道类型
     * @param status 渠道状态
     * @return 渠道分页
     */
    @Operation(summary = "分页查询渠道")
    @GetMapping
    public ChannelPage list(
            @RequestParam(name = "page", defaultValue = "1") @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "agentId", required = false) Long agentId,
            @RequestParam(name = "channelType", required = false) String channelType,
            @RequestParam(name = "status", required = false) String status) {
        return service.list(new ChannelQuery(
                page, size, keyword, agentId, channelType, status));
    }

    /**
     * 查询渠道详情。
     *
     * @param channelId 渠道主键
     * @return 渠道详情
     */
    @Operation(summary = "查询渠道详情")
    @GetMapping("/{channelId}")
    public ChannelView get(@PathVariable("channelId") long channelId) {
        return service.get(channelId);
    }

    /**
     * 创建渠道。
     *
     * @param request 渠道配置
     * @return 新渠道
     */
    @Operation(summary = "创建渠道")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ChannelView create(
            @Valid @RequestBody ChannelRequest request) {
        return service.create(request.toCommand());
    }

    /**
     * 更新渠道。
     *
     * @param channelId 渠道主键
     * @param request 渠道配置
     * @return 更新后的渠道
     */
    @Operation(summary = "更新渠道")
    @PutMapping("/{channelId}")
    public ChannelView update(
            @PathVariable("channelId") long channelId,
            @Valid @RequestBody ChannelRequest request) {
        return service.update(channelId, request.toCommand());
    }

    /**
     * 删除渠道。
     *
     * @param channelId 渠道主键
     */
    @Operation(summary = "删除渠道")
    @DeleteMapping("/{channelId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("channelId") long channelId) {
        service.delete(channelId);
    }

    /**
     * 执行渠道本地自检。
     *
     * @param channelId 渠道主键
     * @return 自检结果
     */
    @Operation(summary = "执行渠道自检")
    @PostMapping("/{channelId}/self-check")
    public SelfCheckView selfCheck(
            @PathVariable("channelId") long channelId) {
        return service.selfCheck(channelId);
    }

    @Schema(name = "AgentChannelRequest")
    public record ChannelRequest(
            @NotBlank @Size(max = 100) String name,
            @NotBlank String channelType,
            @Positive long agentId,
            @NotBlank String publicationMode,
            @Positive Long publicationId,
            boolean enabled,
            @NotBlank String accessPolicy,
            @Size(max = 20000) String welcomeMessage,
            @Size(max = 20000) String fallbackMessage,
            @Positive Integer rateLimitPerMinute,
            @Positive Integer dailyQuota,
            @NotNull List<@NotBlank @Size(max = 100) String> ipAllowlist,
            @NotNull List<@NotBlank @Size(max = 253) String> domainAllowlist,
            @Min(1) int configSchemaVersion,
            @NotNull JsonNode config,
            String secret,
            @NotNull Set<@Positive Long> knowledgeBaseIds) {

        /**
         * 转换为渠道服务命令。
         *
         * @return 渠道命令
         */
        public ChannelCommand toCommand() {
            return new ChannelCommand(
                    name,
                    channelType,
                    agentId,
                    publicationMode,
                    publicationId,
                    enabled,
                    accessPolicy,
                    welcomeMessage,
                    fallbackMessage,
                    rateLimitPerMinute,
                    dailyQuota,
                    ipAllowlist,
                    domainAllowlist,
                    configSchemaVersion,
                    config,
                    secret,
                    knowledgeBaseIds);
        }
    }
}
