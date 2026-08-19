package com.haozgpt.security.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import org.junit.jupiter.api.Test;

class AesGcmCredentialCipherTest {

    private static final String VALID_MASTER_KEY =
            Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes());

    /**
     * 验证凭证密文可以解密，且不会包含接口密钥明文。
     */
    @Test
    void encryptsAndDecryptsCredential() {
        AesGcmCredentialCipher credentialCipher = AesGcmCredentialCipher.fromBase64(VALID_MASTER_KEY);

        String encryptedCredential = credentialCipher.encrypt("sk-test-secret-value");

        assertThat(encryptedCredential).doesNotContain("sk-test-secret-value");
        assertThat(credentialCipher.decrypt(encryptedCredential)).isEqualTo("sk-test-secret-value");
    }

    /**
     * 验证每次加密使用不同随机向量，避免相同密钥产生固定密文。
     */
    @Test
    void usesRandomInitializationVector() {
        AesGcmCredentialCipher credentialCipher = AesGcmCredentialCipher.fromBase64(VALID_MASTER_KEY);

        String firstCiphertext = credentialCipher.encrypt("sk-test-secret-value");
        String secondCiphertext = credentialCipher.encrypt("sk-test-secret-value");

        assertThat(firstCiphertext).isNotEqualTo(secondCiphertext);
    }

    /**
     * 验证主密钥必须是 Base64 编码的 32 字节值。
     */
    @Test
    void rejectsInvalidMasterKey() {
        String shortMasterKey = Base64.getEncoder().encodeToString("too-short".getBytes());

        assertThatThrownBy(() -> AesGcmCredentialCipher.fromBase64(shortMasterKey))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 字节");
        assertThatThrownBy(() -> AesGcmCredentialCipher.fromBase64("not-base64"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Base64");
    }

    /**
     * 验证被篡改的密文不能被解密。
     */
    @Test
    void rejectsTamperedCiphertext() {
        AesGcmCredentialCipher credentialCipher = AesGcmCredentialCipher.fromBase64(VALID_MASTER_KEY);
        String encryptedCredential = credentialCipher.encrypt("sk-test-secret-value");
        String tamperedCredential = encryptedCredential.substring(0, encryptedCredential.length() - 2) + "AA";

        assertThatThrownBy(() -> credentialCipher.decrypt(tamperedCredential))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("凭证解密失败");
    }
}
