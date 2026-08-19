package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.service.AdminAuthenticationService;
import com.haozgpt.module.system.service.AdminAuthenticationService.AuthenticatedAdmin;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "管理员认证")
@RestController
@RequestMapping("/api/admin/v1/auth")
public class AdminAuthController {

    private final AdminAuthenticationService authenticationService;

    /**
     * 创建管理员认证接口。
     *
     * @param authenticationService 管理员认证服务
     */
    public AdminAuthController(AdminAuthenticationService authenticationService) {
        this.authenticationService = authenticationService;
    }

    /**
     * 校验管理员凭证并创建会话 Cookie。
     *
     * @param request 登录请求
     * @return 当前会话
     */
    @Operation(summary = "管理员登录")
    @SecurityRequirements
    @PostMapping("/login")
    public AdminSessionResponse login(@Valid @RequestBody LoginRequest request) {
        return response(authenticationService.login(request.username(), request.password()));
    }

    /**
     * 查询当前管理员会话。
     *
     * @return 当前会话
     */
    @Operation(summary = "查询当前管理员会话")
    @GetMapping("/session")
    public AdminSessionResponse session() {
        return response(authenticationService.currentAdministrator());
    }

    /**
     * 注销当前管理员会话。
     */
    @Operation(summary = "管理员退出")
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout() {
        authenticationService.logout();
    }

    /**
     * 将内部管理员模型转换为公开会话响应。
     *
     * @param administrator 当前管理员
     * @return 会话响应
     */
    private AdminSessionResponse response(AuthenticatedAdmin administrator) {
        return new AdminSessionResponse(
                true,
                new AdminUserResponse(
                        administrator.id(),
                        administrator.username(),
                        administrator.displayName()));
    }

    @Schema(name = "AdminLoginRequest")
    public record LoginRequest(
            @Schema(example = "admin") @NotBlank @Size(max = 64) String username,
            @Schema(example = "Strong-password-example") @NotBlank @Size(max = 256) String password) {
    }

    @Schema(name = "AdminSession")
    public record AdminSessionResponse(
            boolean authenticated,
            AdminUserResponse user) {
    }

    @Schema(name = "AdminUser")
    public record AdminUserResponse(
            long id,
            String username,
            String displayName) {
    }
}
