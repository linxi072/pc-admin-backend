package com.acme.scaffold.security.oauth2;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.security.error.SecurityErrorCode;
import io.jsonwebtoken.Jwts;
import java.security.interfaces.RSAPrivateKey;
import java.time.Duration;
import java.util.Collections;
import java.util.Date;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

/**
 * OAuth2 {@code authorization_code} 授权码签发 / 兑换（一次性、短时效）。
 *
 * <p>授权码为 RS256 签名的 JWT（承载 client_id / redirect_uri / scope / 资源拥有者身份与权限），
 * 由 {@link RsaKeyProvider} 私钥签发、公钥解码（复用同一密钥对，与访问令牌同源）。
 * 兑换时校验签名/过期与 {@code token_use=authorization_code} 用途声明后，以内存
 * {@code usedJtis} 保证一次性使用（防重放），并比对 client_id 与 redirect_uri 与授权时一致。</p>
 *
 * <p>内存态一次性集合：重启即失效，符合授权码「极短生命周期」语义；生产多实例可替换为共享缓存，
 * 当前离线优先、零新依赖。</p>
 */
@Component
public class OAuth2AuthorizationCodeService {

    /** 授权码有效期。RFC 建议尽量短，默认 60 秒。 */
    private static final Duration CODE_TTL = Duration.ofSeconds(60);

    /** 已消费 jti 集合上限：超出后仅清理已过期项；仍有未过期项时按 fail-closed 拒收，避免遗忘有效授权码。 */
    private static final int MAX_USED_JTIS = 10_000;

    private final RsaKeyProvider keys;
    private final NimbusJwtDecoder rs256Decoder;
    /** jti → 授权码过期时间（毫秒）。只清理已过期项，不淘汰仍有效的授权码。 */
    private final Map<String, Long> usedJtis = new ConcurrentHashMap<>();

    public OAuth2AuthorizationCodeService(RsaKeyProvider keys) {
        this.keys = keys;
        this.rs256Decoder = NimbusJwtDecoder.withPublicKey(keys.getPublicKey()).build();
    }

    public record CodeContext(Long userId, String username, Long tenantId, int tokenVersion,
                              Set<String> authorities, Set<String> roles,
                              String clientId, String scope, String redirectUri,
                              String codeChallenge, String codeChallengeMethod) {
    }

    /** 签发授权码（RS256 签名 JWT，绑定 client/redirect/scope 与资源拥有者上下文，含可选 PKCE 挑战）。 */
    public String issue(String clientId, String redirectUri, CodeContext ctx) {
        RSAPrivateKey key = keys.getPrivateKey();
        Date now = new Date();
        Date exp = new Date(now.getTime() + CODE_TTL.toMillis());
        String scope = ctx.scope() == null ? "" : ctx.scope();
        String authorities = ctx.authorities() == null ? "" : String.join(",", ctx.authorities());
        String roles = ctx.roles() == null ? "" : String.join(",", ctx.roles());
        String challenge = ctx.codeChallenge() == null ? "" : ctx.codeChallenge();
        String challengeMethod = ctx.codeChallengeMethod() == null ? "" : ctx.codeChallengeMethod();
        return Jwts.builder()
                .setHeaderParam("kid", keys.getKeyId())
                .subject(ctx.userId().toString())
                .claim("client_id", clientId)
                .claim("redirect_uri", redirectUri == null ? "" : redirectUri)
                .claim("scope", scope)
                .claim("username", ctx.username())
                .claim("authorities", authorities)
                .claim("roles", roles)
                .claim("tokenVersion", ctx.tokenVersion())
                .claim("tid", ctx.tenantId() == null ? 0L : ctx.tenantId())
                .claim("code_challenge", challenge)
                .claim("code_challenge_method", challengeMethod)
                .claim(OAuth2TokenTypes.CLAIM_TOKEN_USE, OAuth2TokenTypes.AUTHORIZATION_CODE)
                .id(UUID.randomUUID().toString())
                .issuedAt(now)
                .expiration(exp)
                .signWith(key, Jwts.SIG.RS256)
                .compact();
    }

    /**
     * 校验并消费（一次性）授权码，返回承载的上下文。
     *
     * @throws BusinessException 授权码无效 / 过期 / 已被使用 / 客户端或 redirect_uri 不匹配
     */
    public CodeContext consume(String code, String clientId, String redirectUri, String codeVerifier) {
        if (code == null || code.isBlank()) {
            throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "授权码缺失");
        }
        Jwt jwt;
        try {
            jwt = rs256Decoder.decode(code);
        } catch (JwtException e) {
            throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "授权码无效或已过期");
        }
        if (!OAuth2TokenTypes.hasUse(jwt, OAuth2TokenTypes.AUTHORIZATION_CODE)) {
            throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "授权码类型无效");
        }
        String jti = jwt.getId();
        if (jti == null) {
            throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "授权码已被使用");
        }
        String jwtClientId = jwt.getClaimAsString("client_id");
        if (!clientId.equals(jwtClientId)) {
            throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "授权码与客户端不匹配");
        }
        String jwtRedirect = jwt.getClaimAsString("redirect_uri");
        if (jwtRedirect == null) {
            jwtRedirect = "";
        }
        String reqRedirect = redirectUri == null ? "" : redirectUri;
        if (!jwtRedirect.equals(reqRedirect)) {
            throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "redirect_uri 不匹配");
        }

        // PKCE 校验（RFC 7636）：授权码绑定了 code_challenge 时，兑换必须携带匹配的 code_verifier
        String challenge = jwt.getClaimAsString("code_challenge");
        if (challenge != null && !challenge.isBlank()) {
            String method = jwt.getClaimAsString("code_challenge_method");
            if (codeVerifier == null || codeVerifier.isBlank()) {
                throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "缺少 code_verifier");
            }
            if (OAuth2TokenRules.CODE_CHALLENGE_METHOD_S256.equals(method)) {
                if (!OAuth2TokenRules.s256(codeVerifier).equals(challenge)) {
                    throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "code_verifier 校验失败");
                }
            } else if (OAuth2TokenRules.CODE_CHALLENGE_METHOD_PLAIN.equals(method)) {
                if (!codeVerifier.equals(challenge)) {
                    throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "code_verifier 校验失败");
                }
            } else {
                throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "不支持的 PKCE 方法");
            }
        }

        // 全部校验通过后才标记已消费，保证非法请求不消耗授权码（仍可重试至过期）。
        // 先清理过期项；putIfAbsent 做原子占位，并发兑换同一授权码只有一个线程成功。
        long nowMillis = System.currentTimeMillis();
        usedJtis.entrySet().removeIf(e -> e.getValue() <= nowMillis);
        long expiresAt = jwt.getExpiresAt() == null
                ? nowMillis + CODE_TTL.toMillis() : jwt.getExpiresAt().toEpochMilli();
        if (usedJtis.putIfAbsent(jti, expiresAt) != null) {
            throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "授权码已被使用");
        }
        // 不再按插入顺序淘汰未过期 jti（HashSet 并无顺序，误删会让已用授权码可重放）。
        // 极端突发超过上限时收回本次占位并拒绝，宁可让客户端稍后重试也不放松一次性约束。
        if (usedJtis.size() > MAX_USED_JTIS) {
            usedJtis.remove(jti, expiresAt);
            throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "授权码兑换请求过多，请稍后重试");
        }

        Long userId = Long.valueOf(jwt.getSubject());
        Object tid = jwt.getClaim("tid");
        Long tenantId = tid instanceof Number n ? n.longValue() : 0L;
        int tokenVersion = jwt.getClaim("tokenVersion") instanceof Number n ? n.intValue() : 1;
        Set<String> authorities = split(jwt.getClaimAsString("authorities"));
        Set<String> roles = split(jwt.getClaimAsString("roles"));
        String scope = jwt.getClaimAsString("scope");
        String retChallenge = jwt.getClaimAsString("code_challenge");
        String retMethod = jwt.getClaimAsString("code_challenge_method");
        return new CodeContext(userId, jwt.getClaimAsString("username"), tenantId, tokenVersion,
                authorities, roles, clientId, scope, jwtRedirect, retChallenge, retMethod);
    }

    private static Set<String> split(String s) {
        if (s == null || s.isBlank()) {
            return Collections.emptySet();
        }
        Set<String> set = new LinkedHashSet<>();
        for (String p : s.split(",")) {
            p = p.trim();
            if (!p.isEmpty()) {
                set.add(p);
            }
        }
        return set;
    }
}
