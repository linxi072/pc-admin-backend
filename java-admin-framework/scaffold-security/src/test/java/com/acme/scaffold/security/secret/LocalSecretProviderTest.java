package com.acme.scaffold.security.secret;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 本地密钥源回归：逻辑键 → 密钥映射的直读语义（默认离线实现）。 */
class LocalSecretProviderTest {

    @Test
    void getShouldReturnPresentAndAbsentKeys() {
        LocalSecretProvider provider = new LocalSecretProvider(Map.of(
                "jwt-secret", "s3cret",
                "previous-jwt-secret", "old"));
        assertEquals(java.util.Optional.of("s3cret"), provider.get("jwt-secret"));
        assertEquals(java.util.Optional.of("old"), provider.get("previous-jwt-secret"));
        assertEquals(java.util.Optional.empty(), provider.get("unknown-key"));
    }

    @Test
    void nullKeyShouldYieldEmptyWithoutThrowing() {
        LocalSecretProvider provider = new LocalSecretProvider(new HashMap<>(Map.of("k", "v")));
        assertEquals(java.util.Optional.empty(), provider.get(null));
    }
}
