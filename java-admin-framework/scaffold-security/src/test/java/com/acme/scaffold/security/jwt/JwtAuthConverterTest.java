package com.acme.scaffold.security.jwt;

import com.acme.scaffold.common.context.CurrentPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** JWT tid 声明恢复登录主体租户作用域回归。 */
class JwtAuthConverterTest {

    private final JwtAuthConverter converter = new JwtAuthConverter();

    @Test
    void restoresNumericAndStringTenantClaim() {
        assertEquals(7L, tenantIdOf(7L));
        assertEquals(9L, tenantIdOf("9"));
        assertEquals(0L, tenantIdOf(null), "历史无 tid 声明令牌回落平台租户");
    }

    private long tenantIdOf(Object tid) {
        Jwt.Builder builder = Jwt.withTokenValue("test-token")
                .header("alg", "HS256")
                .subject("42")
                .claim("username", "alice");
        if (tid != null) {
            builder.claim("tid", tid);
        }
        AbstractAuthenticationToken auth = converter.convert(builder.build());
        CurrentPrincipal principal = (CurrentPrincipal) auth.getPrincipal();
        return principal.tenantId();
    }
}
