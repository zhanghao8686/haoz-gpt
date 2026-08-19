package com.haozgpt.security.core;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class AesGcmCredentialCipher {

    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final String FORMAT_PREFIX = "v1:";
    private static final int MASTER_KEY_LENGTH = 32;
    private static final int INITIALIZATION_VECTOR_LENGTH = 12;
    private static final int AUTHENTICATION_TAG_BITS = 128;

    private final SecretKeySpec masterKey;
    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * 使用已校验的 32 字节主密钥创建加密器。
     *
     * @param masterKey AES-256 主密钥
     */
    private AesGcmCredentialCipher(byte[] masterKey) {
        this.masterKey = new SecretKeySpec(masterKey, "AES");
    }

    /**
     * 解析 Base64 主密钥并校验其必须为 32 字节。
     *
     * @param base64MasterKey Base64 编码的服务端主密钥
     * @return 凭证加密器
     */
    public static AesGcmCredentialCipher fromBase64(String base64MasterKey) {
        if (base64MasterKey == null || base64MasterKey.isBlank()) {
            throw new IllegalStateException("服务端主密钥不能为空");
        }
        byte[] decodedKey;
        try {
            decodedKey = Base64.getDecoder().decode(base64MasterKey);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("服务端主密钥必须使用 Base64 编码", exception);
        }
        if (decodedKey.length != MASTER_KEY_LENGTH) {
            throw new IllegalStateException("服务端主密钥解码后必须为 32 字节");
        }
        return new AesGcmCredentialCipher(decodedKey);
    }

    /**
     * 使用 AES-256-GCM 加密凭证，并把随机向量和密文一起编码保存。
     *
     * @param plaintextCredential 凭证明文
     * @return 带版本标识的密文
     */
    public String encrypt(String plaintextCredential) {
        Objects.requireNonNull(plaintextCredential, "凭证不能为空");
        byte[] initializationVector = new byte[INITIALIZATION_VECTOR_LENGTH];
        secureRandom.nextBytes(initializationVector);
        try {
            Cipher cipher = createCipher(Cipher.ENCRYPT_MODE, initializationVector);
            byte[] ciphertext =
                    cipher.doFinal(plaintextCredential.getBytes(StandardCharsets.UTF_8));
            byte[] payload = ByteBuffer.allocate(initializationVector.length + ciphertext.length)
                    .put(initializationVector)
                    .put(ciphertext)
                    .array();
            return FORMAT_PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("凭证加密失败", exception);
        }
    }

    /**
     * 校验认证标签并解密凭证，密文损坏时不返回任何部分明文。
     *
     * @param encryptedCredential 已保存密文
     * @return 凭证明文
     */
    public String decrypt(String encryptedCredential) {
        if (encryptedCredential == null || !encryptedCredential.startsWith(FORMAT_PREFIX)) {
            throw new IllegalStateException("凭证解密失败");
        }
        try {
            byte[] payload = Base64.getDecoder()
                    .decode(encryptedCredential.substring(FORMAT_PREFIX.length()));
            if (payload.length <= INITIALIZATION_VECTOR_LENGTH) {
                throw new IllegalArgumentException("密文长度不足");
            }
            byte[] initializationVector =
                    java.util.Arrays.copyOfRange(payload, 0, INITIALIZATION_VECTOR_LENGTH);
            byte[] ciphertext =
                    java.util.Arrays.copyOfRange(payload, INITIALIZATION_VECTOR_LENGTH, payload.length);
            Cipher cipher = createCipher(Cipher.DECRYPT_MODE, initializationVector);
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw new IllegalStateException("凭证解密失败", exception);
        }
    }

    /**
     * 创建带认证标签的 AES-GCM 密码器。
     *
     * @param mode 加密或解密模式
     * @param initializationVector 随机向量
     * @return 已初始化密码器
     */
    private Cipher createCipher(int mode, byte[] initializationVector)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(ALGORITHM);
        cipher.init(
                mode,
                masterKey,
                new GCMParameterSpec(AUTHENTICATION_TAG_BITS, initializationVector));
        return cipher;
    }
}
