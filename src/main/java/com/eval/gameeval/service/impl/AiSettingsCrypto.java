package com.eval.gameeval.service.impl;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

/**
 * AI 配置中 API Key 的静态加密。
 *
 * <p>优先使用 {@code app.settings.encryption-key}（环境变量 {@code APP_SETTINGS_ENCRYPTION_KEY}），
 * 未单独配置时回退到非占位的 {@code jwt.secret} 派生，以兼容旧部署；两者都为占位/空时拒绝保存密钥。
 * 密钥变更后旧密文无法解密，界面会提示重新填写 API Key；本类不记录明文、密文或主密钥。</p>
 */
@Component
public class AiSettingsCrypto {
    private static final String PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final String DOMAIN = "gameeval-ai-settings:v1:";
    private static final String PLACEHOLDER_JWT_SECRET = "change-me-to-a-long-random-secret";

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public AiSettingsCrypto(@Value("${app.settings.encryption-key:}") String encryptionKey,
                            @Value("${jwt.secret:}") String jwtSecret) {
        byte[] material = null;
        if (encryptionKey != null && !encryptionKey.isBlank()) {
            material = derive(DOMAIN + "dedicated:" + encryptionKey);
        } else if (jwtSecret != null && !jwtSecret.isBlank() && !PLACEHOLDER_JWT_SECRET.equals(jwtSecret)) {
            material = derive(DOMAIN + "jwt:" + jwtSecret);
        }
        this.key = material == null ? null : new SecretKeySpec(material, "AES");
    }

    public boolean available() {
        return key != null;
    }

    public String encrypt(String plaintext) {
        if (key == null) throw new IllegalStateException("AI settings encryption key is not configured");
        if (plaintext == null) throw new IllegalArgumentException("plaintext is required");
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[iv.length + sealed.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(sealed, 0, payload, iv.length, sealed.length);
            return PREFIX + Base64.getEncoder().withoutPadding().encodeToString(payload);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Unable to encrypt AI settings secret");
        }
    }

    public Optional<String> decrypt(String token) {
        if (key == null || token == null || !token.startsWith(PREFIX)) return Optional.empty();
        try {
            byte[] payload = Base64.getDecoder().decode(token.substring(PREFIX.length()));
            if (payload.length <= IV_BYTES) return Optional.empty();
            byte[] iv = new byte[IV_BYTES];
            byte[] sealed = new byte[payload.length - IV_BYTES];
            System.arraycopy(payload, 0, iv, 0, IV_BYTES);
            System.arraycopy(payload, IV_BYTES, sealed, 0, sealed.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return Optional.of(new String(cipher.doFinal(sealed), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException | GeneralSecurityException failure) {
            return Optional.empty();
        }
    }

    private static byte[] derive(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable");
        }
    }
}
