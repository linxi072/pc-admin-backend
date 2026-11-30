package com.acme.scaffold.security.secret;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.acme.scaffold.security.jwt.JwtProperties;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 密钥解析辅助回归：外部密钥源写入 JWT 配置，未配置键保持原值（环境变量/随机临时密钥不变）。 */
class SecretResolverTest {

    /** 内存版密钥源：按逻辑键返回 Optional。 */
    private static SecretProvider provider(Map<String, String> values) {
        return key -> Optional.ofNullable(values.get(key));
    }

    @Test
    void bothKeysShouldOverwriteJwtFields() {
        JwtProperties jwt = new JwtProperties();
        SecretResolver.resolveJwtSecrets(provider(Map.of(
                "jwt-secret", "s3cret-current",
                "previous-jwt-secret", "s3cret-old")), jwt);
        assertEquals("s3cret-current", jwt.getJwtSecret());
        assertEquals("s3cret-old", jwt.getPreviousJwtSecret());
    }

    @Test
    void missingKeysShouldKeepOriginalValues() {
        JwtProperties jwt = new JwtProperties();
        jwt.setJwtSecret("env-secret");
        // 密钥源不提供 previous-jwt-secret：轮换初值场景，保持原值（随机临时密钥逻辑不变）
        SecretResolver.resolveJwtSecrets(provider(Map.of("jwt-secret", "external")), jwt);
        assertEquals("external", jwt.getJwtSecret(), "提供的键覆盖");
        assertEquals(null, jwt.getPreviousJwtSecret(), "未提供的键不写入");
    }

    @Test
    void emptyProviderShouldLeaveEverythingUntouched() {
        JwtProperties jwt = new JwtProperties();
        jwt.setJwtSecret("env-secret");
        jwt.setPreviousJwtSecret("env-old");
        SecretResolver.resolveJwtSecrets(provider(Map.of()), jwt);
        assertEquals("env-secret", jwt.getJwtSecret());
        assertEquals("env-old", jwt.getPreviousJwtSecret());
    }
}
