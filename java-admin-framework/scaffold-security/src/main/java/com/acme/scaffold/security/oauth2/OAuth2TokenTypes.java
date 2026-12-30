package com.acme.scaffold.security.oauth2;

import org.springframework.security.oauth2.jwt.Jwt;

/**
 * OAuth2 JWT 用途（{@code token_use}）声明口径。
 *
 * <p>访问令牌、授权码与同意令牌共用 {@link RsaKeyProvider} 的同一 RSA 密钥对，
 * 若仅凭签名验真，三者可互相冒充（例如把授权码或 consent_token 直接作为 Bearer
 * 访问令牌访问资源服务器）。故每类 JWT 均写入 {@code token_use} 声明，资源服务器
 * 解码与鉴权转换只接受 {@link #ACCESS_TOKEN}，各类端点仅接受自身预期用途。</p>
 */
public final class OAuth2TokenTypes {

    public static final String CLAIM_TOKEN_USE = "token_use";
    public static final String ACCESS_TOKEN = "access_token";
    public static final String AUTHORIZATION_CODE = "authorization_code";
    public static final String CONSENT_TOKEN = "consent_token";

    private OAuth2TokenTypes() {
    }

    /** 判断 JWT 的 {@code token_use} 是否与预期用途一致；缺失用途声明一律视为不匹配。 */
    public static boolean hasUse(Jwt jwt, String expectedUse) {
        return jwt != null && expectedUse != null
                && expectedUse.equals(jwt.getClaimAsString(CLAIM_TOKEN_USE));
    }

    /** 资源服务器是否接受该 JWT 作为访问令牌。 */
    public static boolean isAccessToken(Jwt jwt) {
        return hasUse(jwt, ACCESS_TOKEN);
    }
}
