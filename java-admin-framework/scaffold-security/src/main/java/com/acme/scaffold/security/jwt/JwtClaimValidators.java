package com.acme.scaffold.security.jwt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * JWT 发行方与受众校验器：与 {@link JwtProvider} / {@code OAuth2TokenProvider} 的签发声明对齐。
 *
 * <p>仅验签与过期校验不足以隔离共享密钥的其他服务：签发端写入 {@code iss}/{@code aud}
 * 却不在解码端核对，跨环境或同源多服务令牌仍可能被当作本系统凭证。本工具统一装配
 * 时间戳 + 发行方 + 受众校验，供 HS256 与 RS256 解码器复用。</p>
 */
public final class JwtClaimValidators {

    private static final String AUDIENCE_ERROR_CODE = "invalid_token_audience";

    private JwtClaimValidators() {
    }

    /** 给 Nimbus 解码器装配时间戳 + 发行方 + 受众校验。 */
    public static void apply(NimbusJwtDecoder decoder, String issuer, String audience) {
        decoder.setJwtValidator(issuerAndAudience(issuer, audience));
    }

    public static OAuth2TokenValidator<Jwt> issuerAndAudience(String issuer, String audience) {
        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        if (issuer != null && !issuer.isBlank()) {
            validators.add(JwtValidators.createDefaultWithIssuer(issuer));
        } else {
            validators.add(JwtValidators.createDefault());
        }
        if (audience != null && !audience.isBlank()) {
            validators.add(token -> {
                if (containsAudience(token, audience)) {
                    return OAuth2TokenValidatorResult.success();
                }
                return OAuth2TokenValidatorResult.failure(new OAuth2Error(
                        AUDIENCE_ERROR_CODE, "JWT 受众不匹配", "https://tools.ietf.org/html/rfc7519#section-4.1.3"));
            });
        }
        return new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<>(validators);
    }

    private static boolean containsAudience(Jwt token, String expected) {
        List<String> audience = token.getAudience();
        if (audience != null && audience.contains(expected)) {
            return true;
        }
        Object raw = token.getClaim("aud");
        if (expected.equals(raw)) {
            return true;
        }
        if (raw instanceof Collection<?> values) {
            return values.contains(expected);
        }
        return false;
    }
}
