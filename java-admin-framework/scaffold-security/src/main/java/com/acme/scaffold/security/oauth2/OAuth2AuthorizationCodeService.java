package com.acme.scaffold.security.oauth2;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.security.error.SecurityErrorCode;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import java.security.interfaces.RSAPrivateKey;
import java.time.Duration;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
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
 * <p>授权码为 RS256 签名的 JWT（承载 client_id / redirect_uri / scope / 资源拥有者身份、租户与权限），
 * 由 {@link RsaKeyProvider} 私钥签发、公钥解码（复用同一密钥对，与访问令牌同源）。
 * 兑换时校验签名/过期后，以内存 {@code usedJtis} 留痕保证一次性使用（防重放），并比对
 * client_id 与 redirect_uri 与授权时一致；同一 jti 的「检查 → 校验 → 标记」按条带锁串行化，
 * 避免并发兑换双花。</p>
 *
 * <p>内存态与有界性（与 ReplayNonceService/CaptchaService 同口径）：留痕按
 * {@code jti -> 授权码过期时间} 记账，超过 {@link #MAX_TRACKED_JTIS} 时惰性清理<b>已过期</b>条目——
 * 过期码在解码阶段即被拒绝（不可能再次兑换），淘汰不影响一次性语义，绝不挤出有效留痕；
 * 条目至多存活 {@link #CODE_TTL}，稳态占用为消费速率 × TTL。兑换串行化用固定条带锁
 * （同一 jti 哈希恒定映射同一锁对象），避免 per-jti 锁对象随历史请求无界增长。
 * 重启即失效，符合授权码「极短生命周期」语义；生产多实例可替换为共享缓存，当前离线优先、零新依赖。</p>
 */
@Component
public class OAuth2AuthorizationCodeService {

    /** 授权码有效期。RFC 建议尽量短，默认 60 秒。 */
    private static final Duration CODE_TTL = Duration.ofSeconds(60);

    /**
     * 已消费授权码留痕上限：超出时惰性清理已过期条目。条目至多存活 {@link #CODE_TTL}，
     * 稳态占用为消费速率 × TTL + 本阈值兜底；只淘汰过期条目，绝不挤出有效留痕。
     */
    public static final int MAX_TRACKED_JTIS = 10_000;

    /** 兑换串行化条带锁数量：授权码兑换为低频端点，64 条带的争用可忽略。 */
    private static final int LOCK_STRIPES = 64;

    private final RsaKeyProvider keys;
    private final NimbusJwtDecoder rs256Decoder;

    /** jti -> 授权码过期时间（epoch millis）：一次性使用留痕，过期即可安全淘汰。 */
    private final ConcurrentHashMap<String, Long> usedJtis = new ConcurrentHashMap<>();

    /** 固定条带锁：同一 jti 哈希恒定映射同一锁对象，临界区语义与 per-jti 锁一致且内存恒定。 */
    private final Object[] lockStripes;

    private final int maxTrackedJtis;

    public OAuth2AuthorizationCodeService(RsaKeyProvider keys) {
        this(keys, MAX_TRACKED_JTIS);
    }

    /** 测试装配：留痕上限可注入，便于验证惰性清理触发路径。 */
    OAuth2AuthorizationCodeService(RsaKeyProvider keys, int maxTrackedJtis) {
        this.keys = keys;
        this.rs256Decoder = NimbusJwtDecoder.withPublicKey(keys.getPublicKey()).build();
        this.maxTrackedJtis = Math.max(maxTrackedJtis, 1);
        Object[] stripes = new Object[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            stripes[i] = new Object();
        }
        this.lockStripes = stripes;
    }

    public record CodeContext(Long userId, String username, int tokenVersion,
                              Set<String> authorities, Set<String> roles,
                              String clientId, String scope, String redirectUri,
                              String codeChallenge, String codeChallengeMethod, Long tenantId) {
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
        JwtBuilder builder = Jwts.builder()
                .setHeaderParam("kid", keys.getKeyId())
                .subject(ctx.userId().toString())
                .claim("client_id", clientId)
                .claim("redirect_uri", redirectUri == null ? "" : redirectUri)
                .claim("scope", scope)
                .claim("username", ctx.username())
                .claim("authorities", authorities)
                .claim("roles", roles)
                .claim("tokenVersion", ctx.tokenVersion())
                .claim("code_challenge", challenge)
                .claim("code_challenge_method", challengeMethod);
        if (ctx.tenantId() != null) {
            builder.claim("tenantId", ctx.tenantId());
        }
        return builder.id(UUID.randomUUID().toString())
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
        String jti = jwt.getId();
        if (jti == null) {
            throw new BusinessException(SecurityErrorCode.OAUTH2_INVALID_GRANT, "授权码已被使用");
        }
        // 留痕惰性清理：仅在超过上限时触发，且只淘汰已过期条目（过期码在解码阶段即被拒绝，
        // 不可能再次兑换），绝不挤出有效留痕——与 ReplayNonceService 同口径。
        if (usedJtis.size() > maxTrackedJtis) {
            purgeExpiredJtis(System.currentTimeMillis());
        }
        // contains → 校验 → add 非原子会让并发兑换双花；同一 jti 恒定映射同一锁对象（固定条带），
        // 把整个临界区串行化且锁集合内存恒定。
        Object lock = lockStripes[(jti.hashCode() & 0x7fffffff) % LOCK_STRIPES];
        synchronized (lock) {
            if (usedJtis.containsKey(jti)) {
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

            // 全部校验通过后才标记已消费，保证非法请求不消耗授权码（仍可重试至过期）
            long expMillis = jwt.getExpiresAt() == null
                    ? System.currentTimeMillis() + CODE_TTL.toMillis()
                    : jwt.getExpiresAt().toEpochMilli();
            usedJtis.put(jti, expMillis);

            Long userId = Long.valueOf(jwt.getSubject());
            int tokenVersion = jwt.getClaim("tokenVersion") instanceof Number n ? n.intValue() : 1;
            Object tenantClaim = jwt.getClaim("tenantId");
            Long tenantId = tenantClaim instanceof Number n ? n.longValue() : null;
            Set<String> authorities = split(jwt.getClaimAsString("authorities"));
            Set<String> roles = split(jwt.getClaimAsString("roles"));
            String scope = jwt.getClaimAsString("scope");
            String retChallenge = jwt.getClaimAsString("code_challenge");
            String retMethod = jwt.getClaimAsString("code_challenge_method");
            return new CodeContext(userId, jwt.getClaimAsString("username"), tokenVersion,
                    authorities, roles, clientId, scope, jwtRedirect, retChallenge, retMethod, tenantId);
        }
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

    /**
     * 惰性清理已过期留痕条目（超过 {@code maxTrackedJtis} 时由消费路径触发，也可监控/测试直调）。
     * 过期码在解码阶段即被拒绝，其留痕可安全移除；有效留痕绝不淘汰。
     *
     * @param nowMillis 当前时间（毫秒）
     * @return 实际清理条数
     */
    int purgeExpiredJtis(long nowMillis) {
        int before = usedJtis.size();
        usedJtis.values().removeIf(exp -> exp <= nowMillis);
        return before - usedJtis.size();
    }

    /** @return 当前一次性留痕条目数（监控/测试用）。 */
    int trackedJtiCount() {
        return usedJtis.size();
    }
}
