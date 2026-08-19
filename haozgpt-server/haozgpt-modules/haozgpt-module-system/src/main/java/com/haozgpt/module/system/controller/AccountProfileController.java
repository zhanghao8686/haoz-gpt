package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.service.AccountService;
import com.haozgpt.module.system.service.AccountService.AccountProfileView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "账号资料")
@RestController
@RequestMapping("/api/admin/v1/account/profile")
public class AccountProfileController {

    private final AccountService accountService;

    /**
     * 创建账号资料接口。
     *
     * @param accountService 账号资料服务
     */
    public AccountProfileController(AccountService accountService) {
        this.accountService = accountService;
    }

    /**
     * 查询当前管理员资料。
     *
     * @return 当前管理员资料
     */
    @Operation(summary = "查询当前管理员资料")
    @GetMapping
    public AccountProfileView getProfile() {
        return accountService.getProfile();
    }

    /**
     * 更新当前管理员展示名。
     *
     * @param request 资料更新请求
     * @return 更新后的管理员资料
     */
    @Operation(summary = "更新当前管理员资料")
    @PutMapping
    public AccountProfileView updateProfile(
            @Valid @RequestBody AccountProfileUpdateRequest request) {
        return accountService.updateDisplayName(request.displayName());
    }

    @Schema(name = "AccountProfileUpdateRequest")
    public record AccountProfileUpdateRequest(
            @NotBlank @Size(max = 100) String displayName) {
    }
}
