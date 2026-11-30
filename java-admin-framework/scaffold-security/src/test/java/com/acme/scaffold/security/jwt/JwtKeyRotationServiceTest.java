package com.acme.scaffold.security.jwt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Base64;
import java.util.Optional;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;

/** JWT 密钥轮换解析回归：kid 四分支路由与未配上一版密钥时的防御。 */
class JwtKeyRotationServiceTest {

    private static final String CURRENT_KID = "k2";
    private static final String PREVIOUS_KID = "k1";

    private static JwtProperties properties(String currentSecret, String previousSecret) {
        JwtProperties properties = new JwtProperties();
        properties.setJwtSecret(currentSecret);
        properties.setKeyId(CURRENT_KID);
        if (previousSecret != null) {
            properties.setPreviousJwtSecret(previousSecret);
            properties.setPreviousKeyId(PREVIOUS_KID);
        }
        return properties;
    }

    /** 32 字节确定性密钥（满足 HMAC-SHA256 ≥256 位要求）。 */
    private static String base64Secret(byte seed) {
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (seed + i);
        }
        return Base64.getEncoder().encodeToString(raw);
    }

    @Test
    void keyForShouldReturnActiveKeyForCurrentKid() {
        JwtProperties properties = properties(base64Secret((byte) 1), base64Secret((byte) 2));
        JwtKeyRotationService service = new JwtKeyRotationService(properties);
        assertEquals(CURRENT_KID, service.activeKid());
        Optional<SecretKey> key = service.keyFor(CURRENT_KID);
        assertTrue(key.isPresent());
        assertSame(service.activeKey(), key.get(), "当前 kid 必须命中 activeKey 同一实例");
    }

    @Test
    void keyForShouldFallbackToActiveKeyWhenKidMissing() {
        JwtProperties properties = properties(base64Secret((byte) 1), base64Secret((byte) 2));
        JwtKeyRotationService service = new JwtKeyRotationService(properties);
        Optional<SecretKey> key = service.keyFor(null);
        assertTrue(key.isPresent(), "旧 token 无 kid 时回退当前密钥（兼容历史令牌）");
        assertSame(service.activeKey(), key.get());
    }

    @Test
    void keyForShouldResolvePreviousKeyDuringRotation() {
        JwtProperties properties = properties(base64Secret((byte) 1), base64Secret((byte) 2));
        JwtKeyRotationService service = new JwtKeyRotationService(properties);
        Optional<SecretKey> key = service.keyFor(PREVIOUS_KID);
        assertTrue(key.isPresent(), "轮换过渡期上一版 kid 必须可解析");
        assertSame(properties.resolvePreviousSigningKey(), key.get());
        assertFalse(key.get().equals(service.activeKey()), "上一版密钥与当前密钥必须不同");
        Optional<SecretKey> previous = service.previousKey();
        assertTrue(previous.isPresent());
        assertSame(key.get(), previous.get());
    }

    @Test
    void keyForShouldRejectUnknownKid() {
        JwtProperties properties = properties(base64Secret((byte) 1), base64Secret((byte) 2));
        JwtKeyRotationService service = new JwtKeyRotationService(properties);
        assertTrue(service.keyFor("unknown-kid").isEmpty(), "未知 kid 拒绝校验");
        assertTrue(service.keyFor("").isEmpty());
    }

    @Test
    void previousKeyShouldBeEmptyWhenPreviousSecretNotConfigured() {
        JwtProperties properties = properties(base64Secret((byte) 1), null);
        JwtKeyRotationService service = new JwtKeyRotationService(properties);
        assertTrue(service.keyFor(PREVIOUS_KID).isEmpty(),
                "未配置 previousJwtSecret 时上一版 kid 必须拒绝");
        assertTrue(service.previousKey().isEmpty());
        // 当前密钥路径不受影响
        assertTrue(service.keyFor(CURRENT_KID).isPresent());
        assertTrue(service.keyFor(null).isPresent());
    }
}
