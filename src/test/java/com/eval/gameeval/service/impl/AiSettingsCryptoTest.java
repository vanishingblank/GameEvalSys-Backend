package com.eval.gameeval.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("AI 配置密钥加密")
class AiSettingsCryptoTest {
    private static final String SECRET = "synthetic-ai-key-for-crypto-test-0123456789";

    @Test
    @DisplayName("AES-GCM 往返解密，每次密文使用随机 IV 且不包含明文")
    void encryptsWithRandomIvAndRoundTrips() {
        AiSettingsCrypto crypto = new AiSettingsCrypto("unit-test-master-key", "unit-test-jwt");

        String first = crypto.encrypt(SECRET);
        String second = crypto.encrypt(SECRET);

        assertThat(first).startsWith("v1:").isNotEqualTo(second).doesNotContain(SECRET);
        assertThat(crypto.available()).isTrue();
        assertThat(crypto.decrypt(first)).contains(SECRET);
        assertThat(crypto.decrypt(second)).contains(SECRET);
    }

    @Test
    @DisplayName("未单独配置主密钥时可由 JWT secret 回退派生")
    void fallsBackToJwtSecret() {
        AiSettingsCrypto encryptor = new AiSettingsCrypto("", "jwt-fallback-secret");
        AiSettingsCrypto decryptor = new AiSettingsCrypto("   ", "jwt-fallback-secret");
        AiSettingsCrypto other = new AiSettingsCrypto("", "rotated-jwt-secret");

        String cipher = encryptor.encrypt(SECRET);

        assertThat(decryptor.decrypt(cipher)).contains(SECRET);
        assertThat(other.decrypt(cipher)).isEmpty();
    }

    @Test
    @DisplayName("篡改、截断或未知前缀的密文一律拒绝")
    void rejectsTamperedOrMalformedCiphertext() {
        AiSettingsCrypto crypto = new AiSettingsCrypto("unit-test-master-key", "");
        String cipher = crypto.encrypt(SECRET);
        char flipped = cipher.charAt(cipher.length() - 2) == 'A' ? 'B' : 'A';
        String tampered = cipher.substring(0, cipher.length() - 2) + flipped + cipher.charAt(cipher.length() - 1);

        assertThat(crypto.decrypt(tampered)).isEmpty();
        assertThat(crypto.decrypt("v1:")).isEmpty();
        assertThat(crypto.decrypt("v1:not-base64!!")).isEmpty();
        assertThat(crypto.decrypt("v0:" + cipher.substring(3))).isEmpty();
        assertThat(crypto.decrypt(null)).isEmpty();
    }

    @Test
    @DisplayName("没有可用主密钥或仅有默认占位 JWT secret 时拒绝加密，不产生弱保护密文")
    void refusesEncryptionWithoutUsableMasterKey() {
        AiSettingsCrypto empty = new AiSettingsCrypto("", "");
        AiSettingsCrypto placeholder = new AiSettingsCrypto("", "change-me-to-a-long-random-secret");

        assertThat(empty.available()).isFalse();
        assertThat(placeholder.available()).isFalse();
        assertThatThrownBy(() -> empty.encrypt(SECRET)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> placeholder.encrypt(SECRET)).isInstanceOf(IllegalStateException.class);
    }
}
