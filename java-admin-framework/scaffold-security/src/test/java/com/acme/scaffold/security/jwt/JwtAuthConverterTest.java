package com.acme.scaffold.security.jwt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.context.CurrentPrincipal;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** JWT → Authentication 转换回归：用户/客户端双令牌形态、scope 映射与数值声明防御。 */
class JwtAuthConverterTest {

    private static final JwtAuthConverter CONVERTER = new JwtAuthConverter();

    private static Jwt jwt(Map<String, Object> claims) {
        return new Jwt("token", Instant.now(), Instant.now().plusSeconds(60),
                Map.of("alg", "HS256"), claims);
    }

    @Test
    void numericSubjectShouldMapToInteractiveUser() {
        Jwt token = jwt(Map.of(
                "sub", "1001",
                "username", "zhangsan",
                "authorities", "system:user:read, system:user:write",
                "roles", "ADMIN, OPS",
                "tokenVersion", 3,
                "clientId", "admin-web",
                "tenantId", 5));
        var auth = CONVERTER.convert(token);
        CurrentPrincipal principal = (CurrentPrincipal) auth.getPrincipal();
        assertEquals(1001L, principal.userId());
        assertEquals("zhangsan", principal.username());
        assertEquals(5L, principal.tenantId(), "数值声明按 Number 取 long（禁硬编码 0）");
        assertEquals("admin-web", principal.clientId());
        assertEquals(3, principal.tokenVersion(), "数值声明按 Number 取 intValue");
        assertEquals(Set.of("ADMIN", "OPS"), principal.roles(), "角色逗号分隔去空白");
        assertEquals(Set.of("system:user:read", "system:user:write"), principal.permissions());
        assertTrue(auth.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                .allMatch(a -> a.startsWith("system:user:")), "权限码映射为 GrantedAuthority");
    }

    @Test
    void missingTokenVersionShouldFallbackToOne() {
        Jwt token = jwt(Map.of("sub", "1001", "username", "u"));
        CurrentPrincipal principal = (CurrentPrincipal) CONVERTER.convert(token).getPrincipal();
        assertEquals(1, principal.tokenVersion(), "缺失或非数值回落 1（兼容历史 token）");
        assertNull(principal.tenantId(), "无租户声明保留 null（禁硬编码 0）");
        assertTrue(principal.roles().isEmpty());
        assertTrue(principal.permissions().isEmpty());
    }

    @Test
    void nonNumericSubjectShouldMapToOAuth2Client() {
        Jwt token = jwt(Map.of(
                "sub", "admin-web",
                "clientId", "admin-web",
                "scope", "read write"));
        var auth = CONVERTER.convert(token);
        CurrentPrincipal principal = (CurrentPrincipal) auth.getPrincipal();
        assertNull(principal.userId(), "客户端令牌无用户身份");
        assertEquals("admin-web", principal.username(), "username 回落 clientId");
        assertTrue(auth.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                .anyMatch(a -> a.equals("SCOPE_read")), "scope 映射为 SCOPE_ 权限");
        assertTrue(auth.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                .anyMatch(a -> a.equals("SCOPE_write")));
    }

    @Test
    void oauth2StandardClientIdClaimShouldBePickedUp() {
        // OAuth2 标准令牌用 client_id（下划线），交互式用 clientId；两者都映射
        Jwt token = jwt(Map.of("sub", "svc-client", "client_id", "svc-client"));
        CurrentPrincipal principal = (CurrentPrincipal) CONVERTER.convert(token).getPrincipal();
        assertEquals("svc-client", principal.clientId());
        assertEquals("svc-client", principal.username(), "clientId 缺失时回落 subject");
    }
}
