package com.acme.scaffold.security.oauth2;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

/** OAuth2 令牌自省（RFC 7662）响应纯函数回归：活跃响应声明映射与失效兜底形态。 */
class OAuth2IntrospectRulesTest {

    private static Jwt jwt(Map<String, Object> claims, Instant issuedAt, Instant expiresAt) {
        return new Jwt("token-value", issuedAt, expiresAt,
                Map.of("alg", "RS256"), claims);
    }

    @Test
    void buildResponseShouldMapStandardClaims() {
        Jwt token = jwt(Map.ofEntries(
                        Map.entry("scope", "read write"),
                        Map.entry("client_id", "admin-web"),
                        Map.entry("username", "admin"),
                        Map.entry("sub", "1001"),
                        Map.entry("aud", "scaffold-api"),
                        Map.entry("iss", "https://sso.example.com"),
                        Map.entry("authorities", "system:user:read")),
                Instant.ofEpochSecond(1_700_000_000L),
                Instant.ofEpochSecond(1_700_003_600L));
        Map<String, Object> out = OAuth2IntrospectRules.buildResponse(token);
        assertEquals(true, out.get("active"));
        assertEquals("Bearer", out.get("token_type"));
        assertEquals("read write", out.get("scope"));
        assertEquals("admin-web", out.get("client_id"));
        assertEquals("admin", out.get("username"));
        assertEquals("1001", out.get("sub"));
        assertEquals("scaffold-api", out.get("aud"));
        assertEquals("https://sso.example.com", out.get("iss"));
        assertEquals(1_700_003_600L, out.get("exp"));
        assertEquals(1_700_000_000L, out.get("iat"));
        assertEquals("system:user:read", out.get("authorities"));
    }

    @Test
    void usernameShouldFallBackToSubjectAndOptionalClaimsOmitted() {
        // username 缺省时回退 sub；可选声明缺省时不进入响应体（RFC 7662 允许按需返回）
        Jwt token = jwt(Map.of("sub", "2002"),
                Instant.ofEpochSecond(1_700_000_000L), Instant.ofEpochSecond(1_700_003_600L));
        Map<String, Object> out = OAuth2IntrospectRules.buildResponse(token);
        assertEquals("2002", out.get("username"));
        assertEquals("2002", out.get("sub"));
        assertEquals(true, out.get("active"));
        assertEquals(6, out.size(), "active/token_type/username/sub/exp/iat，可选声明不出现");
    }

    @Test
    void inactiveShouldReturnMinimalBody() {
        Map<String, Object> out = OAuth2IntrospectRules.inactive();
        assertEquals(Map.of("active", false), out);
    }
}
