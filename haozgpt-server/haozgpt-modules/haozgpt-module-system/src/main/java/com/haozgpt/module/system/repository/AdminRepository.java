package com.haozgpt.module.system.repository;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AdminRepository {

    private static final long INITIALIZATION_LOCK_ID = 2_026_081_205L;

    private final JdbcClient jdbcClient;

    /**
     * 创建管理员仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public AdminRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 获取数据库事务级锁，避免多个实例同时初始化管理员。
     */
    public void lockInitialization() {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(:lockId)")
                .param("lockId", INITIALIZATION_LOCK_ID)
                .query()
                .singleValue();
    }

    /**
     * 查询管理员数量。
     *
     * @return 管理员数量
     */
    public long countAdministrators() {
        return jdbcClient.sql("SELECT count(*) FROM sys_user")
                .query(Long.class)
                .single();
    }

    /**
     * 创建首次管理员账号。
     *
     * @param username 登录名
     * @param passwordHash 密码哈希
     */
    public void createAdministrator(String username, String passwordHash) {
        jdbcClient.sql(
                        """
                        INSERT INTO sys_user (username, password_hash)
                        VALUES (:username, :passwordHash)
                        """)
                .param("username", username)
                .param("passwordHash", passwordHash)
                .update();
    }

    /**
     * 按登录名查询管理员。
     *
     * @param username 登录名
     * @return 管理员账号
     */
    public Optional<AdminAccount> findByUsername(String username) {
        return jdbcClient.sql(
                        """
                        SELECT id, username, password_hash, display_name, status
                        FROM sys_user
                        WHERE username = :username
                        """)
                .param("username", username)
                .query((resultSet, rowNumber) -> new AdminAccount(
                        resultSet.getLong("id"),
                        resultSet.getString("username"),
                        resultSet.getString("password_hash"),
                        resultSet.getString("display_name"),
                        resultSet.getString("status")))
                .optional();
    }

    /**
     * 按主键查询管理员。
     *
     * @param userId 管理员主键
     * @return 管理员账号
     */
    public Optional<AdminAccount> findById(long userId) {
        return jdbcClient.sql(
                        """
                        SELECT id, username, password_hash, display_name, status
                        FROM sys_user
                        WHERE id = :userId
                        """)
                .param("userId", userId)
                .query((resultSet, rowNumber) -> new AdminAccount(
                        resultSet.getLong("id"),
                        resultSet.getString("username"),
                        resultSet.getString("password_hash"),
                        resultSet.getString("display_name"),
                        resultSet.getString("status")))
                .optional();
    }

    /**
     * 更新管理员最后登录时间。
     *
     * @param userId 管理员主键
     */
    public void updateLastLoginTime(long userId) {
        jdbcClient.sql(
                        """
                        UPDATE sys_user
                        SET last_login_at = CURRENT_TIMESTAMP,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :userId
                        """)
                .param("userId", userId)
                .update();
    }

    public record AdminAccount(
            long id,
            String username,
            String passwordHash,
            String displayName,
            String status) {
    }
}
