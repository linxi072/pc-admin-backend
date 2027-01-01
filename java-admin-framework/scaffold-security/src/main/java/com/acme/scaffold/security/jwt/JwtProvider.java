package com.acme.scaffold.security.jwt;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.security.jwt.JwtKeyRotationService;
import com.acme.scaffold.security.oauth2.OAuth2TokenTypes;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import java.util.Date;

import java.util.UUID;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

/**
 * Access Token 签发与解析。使用 HS256，密钥来自 {@link JwtKeyRotationService}（支持密钥轮换）。
 * 仅承载非敏感声明：用户 ID、用户名、权限码、角色、tokenVersion、tid 与 token_use。
 *
 * <p>{@code @DependsOn("secretBootstrap")} 保证 vault 模式下的外部密钥先于本 Bean 初始化；
 * 签发时实时调用 {@link JwtKeyRotationService#activeKey()}，不在构造期缓存临时密钥，
 * 避免启动顺序或密钥轮换导致「签发的令牌被解码器拒绝」。</p>
 */
@Component
@DependsOn("secretBootstrap")
public class JwtProvider {

    private final JwtProperties properties;
    private final JwtKeyRotationService rotation;

    public JwtProvider(JwtProperties properties, JwtKeyRotationService rotation) {
        this.properties = properties;
        this.rotation = rotation;
    }

    public String generateAccessToken(CurrentPrincipal principal) {
        long ttlMillis = properties.getAccessTokenTtl().toMillis();
        Date now = new Date();
        Date exp = new Date(now.getTime() + ttlMillis);
        String authorities = principal.permissions() == null ? "" : String.join(",", principal.permissions());
        String roles = principal.roles() == null ? "" : String.join(",", principal.roles());
        return Jwts.builder()
                .setHeaderParam("kid", rotation.activeKid())
                .subject(String.valueOf(principal.userId()))
                .issuer(properties.getIssuer())
                .issuedAt(now)
                .expiration(exp)
                .claim("username", principal.username())
                .claim("authorities", authorities)
                .claim("roles", roles)
                .claim("tokenVersion", principal.tokenVersion() == null ? 1 : principal.tokenVersion())
                // 与 TenantProperties.claimName=tid 对齐：租户隔离开启时由该声明恢复登录主体租户作用域
                .claim("tid", principal.tenantId() == null ? 0L : principal.tenantId())
                .claim("clientId", principal.clientId())
                .claim("aud", properties.getAudience())
                .claim(OAuth2TokenTypes.CLAIM_TOKEN_USE, OAuth2TokenTypes.ACCESS_TOKEN)
                .id(UUID.randomUUID().toString())
                .signWith(rotation.activeKey(), Jwts.SIG.HS256)
                .compact();
    }

    public Claims parse(String token) {
        return Jwts.parser()
                .requireIssuer(properties.getIssuer())
                .requireAudience(properties.getAudience())
                .keyLocator(header -> {
                    Object kid = header.get("kid");
                    return rotation.keyFor(kid == null ? null : kid.toString()).orElse(null);
                })
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
