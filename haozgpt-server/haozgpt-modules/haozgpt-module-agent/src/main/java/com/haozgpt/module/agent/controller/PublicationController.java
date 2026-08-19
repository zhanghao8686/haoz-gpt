package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.PublicationService;
import com.haozgpt.module.agent.service.PublicationService.ApiTokenView;
import com.haozgpt.module.agent.service.PublicationService.CreatedApiTokenView;
import com.haozgpt.module.agent.service.PublicationService.PublicationView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Agent 发布")
@RestController
@RequestMapping("/api/admin/v1/agents/{agentId}")
public class PublicationController {

    private final PublicationService publicationService;

    /**
     * 创建 Agent 发布管理接口。
     *
     * @param publicationService 发布服务
     */
    public PublicationController(PublicationService publicationService) {
        this.publicationService = publicationService;
    }

    /**
     * 发布当前 Agent 草稿。
     *
     * @param agentId Agent 主键
     * @return 新发布版本
     */
    @Operation(summary = "发布当前 Agent 草稿")
    @PostMapping("/publications")
    @ResponseStatus(HttpStatus.CREATED)
    public PublicationView publish(@PathVariable("agentId") long agentId) {
        return publicationService.publish(agentId);
    }

    /**
     * 查询当前线上发布版本。
     *
     * @param agentId Agent 主键
     * @return 当前发布版本
     */
    @Operation(summary = "查询当前 Agent 发布版本")
    @GetMapping("/publication")
    public PublicationView getCurrentPublication(
            @PathVariable("agentId") long agentId) {
        return publicationService.getCurrentPublication(agentId);
    }

    /**
     * 下线当前 Agent 发布版本。
     *
     * @param agentId Agent 主键
     */
    @Operation(summary = "下线当前 Agent 发布版本")
    @PostMapping("/offline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void offline(@PathVariable("agentId") long agentId) {
        publicationService.offline(agentId);
    }

    /**
     * 创建开放 API Token。
     *
     * @param agentId Agent 主键
     * @param request Token 配置
     * @return 仅本次返回明文的新 Token
     */
    @Operation(summary = "创建 Agent API Token")
    @PostMapping("/api-tokens")
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedApiTokenView createApiToken(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody ApiTokenRequest request) {
        return publicationService.createApiToken(agentId, request.name());
    }

    /**
     * 查询 Agent API Token。
     *
     * @param agentId Agent 主键
     * @return 不含明文和摘要的 Token 列表
     */
    @Operation(summary = "查询 Agent API Token")
    @GetMapping("/api-tokens")
    public List<ApiTokenView> listApiTokens(
            @PathVariable("agentId") long agentId) {
        return publicationService.listApiTokens(agentId);
    }

    /**
     * 撤销 Agent API Token。
     *
     * @param agentId Agent 主键
     * @param tokenId Token 主键
     */
    @Operation(summary = "撤销 Agent API Token")
    @DeleteMapping("/api-tokens/{tokenId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeApiToken(
            @PathVariable("agentId") long agentId,
            @PathVariable("tokenId") long tokenId) {
        publicationService.revokeApiToken(agentId, tokenId);
    }

    @Schema(name = "AgentApiTokenRequest")
    public record ApiTokenRequest(@NotBlank @Size(max = 100) String name) {
    }
}
