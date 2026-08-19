package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.repository.entity.SystemUserEntity;
import com.haozgpt.module.system.repository.mapper.SystemUserMapper;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    private final CurrentAdministratorApi currentAdministratorApi;
    private final SystemUserMapper userMapper;

    /**
     * 创建账号资料服务。
     *
     * @param currentAdministratorApi 当前管理员能力
     * @param userMapper 管理员用户 Mapper
     */
    public AccountService(
            CurrentAdministratorApi currentAdministratorApi,
            SystemUserMapper userMapper) {
        this.currentAdministratorApi = currentAdministratorApi;
        this.userMapper = userMapper;
    }

    /**
     * 查询当前管理员资料。
     *
     * @return 当前管理员资料
     */
    public AccountProfileView getProfile() {
        return toView(requireUser(currentAdministratorApi.currentAdministratorId()));
    }

    /**
     * 更新当前管理员展示名。
     *
     * @param displayName 新展示名
     * @return 更新后的管理员资料
     */
    @Transactional
    public AccountProfileView updateDisplayName(String displayName) {
        if (displayName == null || displayName.isBlank() || displayName.length() > 100) {
            throw new HaozGptProblemException(
                    HttpStatus.BAD_REQUEST,
                    "invalid-account-profile",
                    "个人资料无效",
                    "展示名不能为空且最多 100 个字符");
        }
        long userId = currentAdministratorApi.currentAdministratorId();
        SystemUserEntity user = new SystemUserEntity();
        user.setId(userId);
        user.setDisplayName(displayName.trim());
        if (userMapper.updateById(user) == 0) {
            throw accountNotFound();
        }
        return toView(requireUser(userId));
    }

    /**
     * 查询必须存在的管理员用户。
     *
     * @param userId 管理员主键
     * @return 管理员用户
     */
    private SystemUserEntity requireUser(long userId) {
        SystemUserEntity user = userMapper.selectById(userId);
        if (user == null) {
            throw accountNotFound();
        }
        return user;
    }

    /**
     * 将用户实体转换为账号资料视图。
     *
     * @param user 管理员用户
     * @return 账号资料视图
     */
    private AccountProfileView toView(SystemUserEntity user) {
        String displayName = user.getDisplayName() == null || user.getDisplayName().isBlank()
                ? user.getUsername()
                : user.getDisplayName();
        return new AccountProfileView(
                user.getId(),
                user.getUsername(),
                displayName,
                user.getStatus(),
                user.getCreatedAt(),
                user.getLastLoginAt());
    }

    /**
     * 创建账号不存在错误。
     *
     * @return 账号不存在错误
     */
    private HaozGptProblemException accountNotFound() {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "account-not-found",
                "账号不存在",
                "当前管理员账号不存在");
    }

    public record AccountProfileView(
            long id,
            String username,
            String displayName,
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime lastLoginAt) {
    }
}
