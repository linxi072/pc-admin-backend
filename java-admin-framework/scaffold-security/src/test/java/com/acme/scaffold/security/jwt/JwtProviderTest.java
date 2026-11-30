package com.acme.scaffold.security.jwt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.context.CurrentPrincipal;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Access Token 签发/解析回归：声明无损往返、kid 头写入与密钥轮换兼容。 */
class JwtProviderTest {

    private static final String CURRENT_KID = "k-cur";
    private static final String PREVIOUS_KID = "k-prev";

    private JwtProperties properties;
    private JwtProvider provider;

    @BeforeEach
    void setUp() {
        properties = new JwtProperties();
        properties.setJwtSecret(base64Secret((byte) 1));
        properties.setPreviousJwtSecret(base64Secret((byte) 2));
        properties.setKeyId(CURRENT_KID);
        properties.setPreviousKeyId(PREVIOUS_KID);
        properties.setIssuer("scaffold-test");
        properties.setAudience("test-api");
        properties.setAccessTokenTtl(java.time.Duration.ofMinutes(30));
        provider = new JwtProvider(properties, new JwtKeyRotationService(properties));
    }

    private static String base64Secret(byte seed) {
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (seed + i);
        }
        return Base64.getEncoder().encodeToString(raw);
    }

    private static CurrentPrincipal principal(Integer tokenVersion) {
        Set<String> roles = new LinkedHashSet<>();
        roles.add("ADMIN");
        roles.add("OPS");
        Set<String> permissions = new LinkedHashSet<>();
        permissions.add("user:read");
        permissions.add("user:write");
        return new CurrentPrincipal(1001L, "zhangsan", "张三", 5L, "admin-web", tokenVersion,
                roles, permissions);
    }

    private static String headerJson(String token) {
        String header = new String(Base64.getUrlDecoder().decode(token.split("\\.")[0]),
                StandardCharsets.UTF_8);
        return header;
    }

    @Test
    void generateThenParseShouldPreserveAllClaims() {
        Claims claims = provider.parse(provider.generateAccessToken(principal(3)));
        assertEquals("1001", claims.getSubject());
        assertEquals("scaffold-test", claims.getIssuer());
        assertEquals("zhangsan", claims.get("username", String.class));
        assertEquals("user:read,user:write", claims.get("authorities", String.class),
                "权限逗号拼接且保持传入顺序");
        assertEquals("ADMIN,OPS", claims.get("roles", String.class));
        assertEquals(3, claims.get("tokenVersion", Integer.class));
        assertEquals("admin-web", claims.get("clientId", String.class));
        assertEquals(5L, claims.get("tenantId", Long.class), "租户 ID 必须随令牌下发");
        assertTrue(claims.getAudience().contains("test-api"),
                "jjwt 0.12 将 aud 规范化为集合: " + claims.getAudience());
    }

    @Test
    void tokenShouldCarryActiveKidHeader() {
        String token = provider.generateAccessToken(principal(1));
        assertTrue(headerJson(token).contains("\"kid\":\"" + CURRENT_KID + "\""),
                "签发必须写当前 kid 头: " + headerJson(token));
    }

    @Test
    void missingTokenVersionShouldDefaultToOne() {
        Claims claims = provider.parse(provider.generateAccessToken(principal(null)));
        assertEquals(1, claims.get("tokenVersion", Integer.class), "缺省 tokenVersion 回落 1");
    }

    @Test
    void nullRoleAndPermissionSetsShouldSerializeAsEmptyStrings() {
        CurrentPrincipal bare = new CurrentPrincipal(1L, "u", "u", null, "pc", 1, null, null);
        Claims claims = provider.parse(provider.generateAccessToken(bare));
        assertEquals("", claims.get("authorities", String.class));
        assertEquals("", claims.get("roles", String.class));
    }

    @Test
    void tokenSignedByPreviousKeyShouldParseDuringRotation() {
        // 模拟上一版本密钥签发的旧 token（带上一版 kid 头）
        String legacyToken = Jwts.builder()
                .setHeaderParam("kid", PREVIOUS_KID)
                .subject("2002")
                .claim("username", "legacy-user")
                .claim("tenantId", 7L)
                .signWith(properties.resolvePreviousSigningKey(), Jwts.SIG.HS256)
                .compact();
        Claims claims = provider.parse(legacyToken);
        assertEquals("2002", claims.getSubject());
        assertEquals("legacy-user", claims.get("username", String.class));
        assertEquals(7L, claims.get("tenantId", Long.class));
    }

    @Test
    void unknownKidTokenShouldBeRejected() {
        String forgedToken = Jwts.builder()
                .setHeaderParam("kid", "unknown")
                .subject("1")
                .signWith(properties.resolveSigningKey(), Jwts.SIG.HS256)
                .compact();
        assertThrows(Exception.class, () -> provider.parse(forgedToken),
                "未知 kid 无法解析出密钥，校验必须失败");
    }

    @Test
    void tokenSignedWithAlienSecretShouldBeRejected() {
        // kid 合法但签名密钥不是任何登记密钥 → 签名校验失败
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (0x7F - i);
        }
        String tamperedToken = Jwts.builder()
                .setHeaderParam("kid", CURRENT_KID)
                .subject("1")
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(raw), Jwts.SIG.HS256)
                .compact();
        assertThrows(Exception.class, () -> provider.parse(tamperedToken), "签名不符必须拒绝");
    }
}
