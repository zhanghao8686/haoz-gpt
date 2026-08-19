package com.haozgpt.module.system.service;

import cn.dev33.satoken.stp.StpUtil;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.repository.AdminRepository;
import com.haozgpt.module.system.repository.AdminRepository.AdminAccount;
import com.haozgpt.security.core.Pbkdf2PasswordHasher;
import com.haozgpt.web.error.HaozGptProblemException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminAuthenticationService implements CurrentAdministratorApi {

    private final AdminRepository adminRepository;
    private final Pbkdf2PasswordHasher passwordHasher;

    /**
     * 创建管理员认证服务。
     *
     * @param adminRepository 管理员仓储
     * @param passwordHasher 密码哈希器
     */
    public AdminAuthenticationService(
            AdminRepository adminRepository,
            Pbkdf2PasswordHasher passwordHasher) {
        this.adminRepository = adminRepository;
        this.passwordHasher = passwordHasher;
    }

    /**
     * 在空用户表中创建唯一管理员，配置无效时阻止首次启动。
     *
     * @param username 部署配置的管理员登录名
     * @param password 部署配置的管理员密码
     */
    @Transactional
    public void initializeAdministrator(String username, String password) {
        adminRepository.lockInitialization();
        if (adminRepository.countAdministrators() > 0) {
            return;
        }
        if (username == null || username.isBlank()) {
            throw new IllegalStateException("首次启动必须配置管理员用户名");
        }
        if (password == null || password.length() < 12) {
            throw new IllegalStateException("首次启动管理员密码至少需要 12 个字符");
        }
        adminRepository.createAdministrator(username.trim(), passwordHasher.hash(password));
    }

    /**
     * 校验管理员凭证并创建 Sa-Token 会话。
     *
     * @param username 登录名
     * @param password 密码
     * @return 当前管理员
     */
    @Transactional
    public AuthenticatedAdmin login(String username, String password) {
        AdminAccount account = adminRepository.findByUsername(username)
                .filter(candidate -> "ENABLED".equals(candidate.status()))
                .filter(candidate -> passwordHasher.matches(password, candidate.passwordHash()))
                .orElseThrow(this::invalidCredentials);
        adminRepository.updateLastLoginTime(account.id());
        StpUtil.login(account.id());
        return new AuthenticatedAdmin(
                account.id(),
                account.username(),
                account.displayName());
    }

    /**
     * 查询当前会话对应的管理员，账号失效时同步注销会话。
     *
     * @return 当前管理员
     */
    public AuthenticatedAdmin currentAdministrator() {
        long userId = StpUtil.getLoginIdAsLong();
        return adminRepository.findById(userId)
                .filter(account -> "ENABLED".equals(account.status()))
                .map(account -> new AuthenticatedAdmin(
                        account.id(),
                        account.username(),
                        account.displayName()))
                .orElseThrow(() -> {
                    StpUtil.logout();
                    return new HaozGptProblemException(
                            HttpStatus.UNAUTHORIZED,
                            "unauthenticated",
                            "未登录",
                            "管理员会话已失效");
                });
    }

    /**
     * 返回当前登录管理员主键。
     *
     * @return 管理员主键
     */
    @Override
    public long currentAdministratorId() {
        return currentAdministrator().id();
    }

    /**
     * 注销当前管理员会话。
     */
    public void logout() {
        StpUtil.logout();
    }

    /**
     * 创建不区分用户名或密码的稳定认证错误。
     *
     * @return 认证错误
     */
    private HaozGptProblemException invalidCredentials() {
        return new HaozGptProblemException(
                HttpStatus.UNAUTHORIZED,
                "invalid-credentials",
                "登录失败",
                "用户名或密码错误");
    }

    public record AuthenticatedAdmin(
            long id,
            String username,
            String displayName) {
    }
}
