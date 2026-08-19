package com.haozgpt.security.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class Pbkdf2PasswordHasherTest {

    /**
     * 验证密码哈希可以校验正确密码，并拒绝错误密码。
     */
    @Test
    void hashesAndVerifiesPassword() {
        Pbkdf2PasswordHasher passwordHasher = new Pbkdf2PasswordHasher();

        String passwordHash = passwordHasher.hash("Strong-password-2026");

        assertThat(passwordHash).doesNotContain("Strong-password-2026");
        assertThat(passwordHasher.matches("Strong-password-2026", passwordHash)).isTrue();
        assertThat(passwordHasher.matches("wrong-password", passwordHash)).isFalse();
    }

    /**
     * 验证相同密码使用不同随机盐生成不同哈希。
     */
    @Test
    void usesRandomSaltForEachPasswordHash() {
        Pbkdf2PasswordHasher passwordHasher = new Pbkdf2PasswordHasher();

        String firstHash = passwordHasher.hash("Strong-password-2026");
        String secondHash = passwordHasher.hash("Strong-password-2026");

        assertThat(firstHash).isNotEqualTo(secondHash);
    }

    /**
     * 验证损坏的密码哈希不会导致登录流程抛出内部异常。
     */
    @Test
    void rejectsMalformedPasswordHash() {
        Pbkdf2PasswordHasher passwordHasher = new Pbkdf2PasswordHasher();

        assertThat(passwordHasher.matches("Strong-password-2026", "broken-value")).isFalse();
    }
}
