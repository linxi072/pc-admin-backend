package com.acme.scaffold.security.oauth2;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.common.oauth2.OpenApiClientRules;
import com.acme.scaffold.security.oauth2.dto.ConsentRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.bind.annotation.PostMapping;

import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * OAuth2 用户同意(consent)端点（{@code POST /oauth2/consent}，#900）。
 *
 * <p>由授权端点经 {@code consent_required} 引导至此：前端展示同意页后，携带签名
 * {@code consent_token} 回传 allow/deny 决策。允许后记录同意（支持「记住授权」），并签发一次性授权码
 * （code 绑定 consent_token 中的 PKCE 挑战、scope 与 redirect_uri），由调用方继续走令牌端点兑换。</p>
 *
 * <p>端点要求已认证（Bearer）；且 consent_token 的 subject 须与当前登录用户一致，杜绝跨用户授权。
 * consent_token 的 {@code jti} 在签发授权码前一次性消费，防止有效期内重放换取多个授权码/令牌。</p>
 */
@RestController
@RequestMapping("/oauth2")
public class OAuth2ConsentEndpoint {

    /** 已消费 consent_token jti 的最大保留数（有界，按过期时间淘汰）。 */
    private static final int MAX_CONSUMED_JTIS = 10_000;

    private final Map<String, Long> consumedJtis = new ConcurrentHashMap<>();
    private final OAuth2AuthorizationCodeService codeService;
    private final OAuth2ConsentService consentService;
    private final OAuth2ClientDataPort clientPort;
    private final NimbusJwtDecoder rs256Decoder;

    public OAuth2ConsentEndpoint(OAuth2AuthorizationCodeService codeService,
                                 OAuth2ConsentService consentService,
                                 OAuth2ClientDataPort clientPort,
                                 RsaKeyProvider keys) {
        this.codeService = codeService;
        this.consentService = consentService;
        this.clientPort = clientPort;
        this.rs256Decoder = NimbusJwtDecoder.withPublicKey(keys.getPublicKey()).build();
    }

    @PostMapping(value = "/consent", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> consent(@RequestBody ConsentRequest body) {
        Jwt jwt;
        try {
            jwt = rs256Decoder.decode(body.consentToken());
        } catch (JwtException e) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", "consent_token 无效或已过期");
        }
        if (!OAuth2TokenTypes.hasUse(jwt, OAuth2TokenTypes.CONSENT_TOKEN)) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", "consent_token 类型无效");
        }

        CurrentPrincipal principal = currentPrincipal();
        if (principal == null || principal.userId() == null) {
            return error(HttpStatus.UNAUTHORIZED, "login_required", "资源拥有者未认证");
        }
        if (!principal.userId().toString().equals(jwt.getSubject())) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", "consent_token 与当前用户不匹配");
        }

        String clientId = jwt.getClaimAsString("client_id");
        String scope = jwt.getClaimAsString("scope");
        String redirectUri = jwt.getClaimAsString("redirect_uri");
        if (redirectUri == null) {
            redirectUri = "";
        }
        String state = jwt.getClaimAsString("state");
        if (state == null) {
            state = "";
        }

        // 客户端有效性与 redirect_uri 白名单由服务端复核：前端仅展示未验签 payload，
        // 不得据其直接跳转（否则拒绝授权路径可被构造成开放重定向）。
        OAuth2ClientView client;
        try {
            client = clientPort.getActive(clientId);
        } catch (BusinessException e) {
            return error(HttpStatus.UNAUTHORIZED, "invalid_client", "客户端无效或未启用");
        }
        if (!OpenApiClientRules.isRedirectUriAllowed(client.redirectUris(), redirectUri)) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "redirect_uri 不在客户端登记的白名单中");
        }

        if (!"allow".equals(body.decision())) {
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("error", "access_denied");
            resp.put("redirect_uri", redirectUri);
            if (!state.isEmpty()) {
                resp.put("state", state);
            }
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(resp);
        }

        String jti = jwt.getId();
        if (jti == null || jti.isBlank()
                || !consumeJti(jti, jwt.getExpiresAt() == null
                        ? System.currentTimeMillis() + 60_000L : jwt.getExpiresAt().toEpochMilli())) {
            return error(HttpStatus.BAD_REQUEST, "invalid_grant", "consent_token 无效、缺少 jti 或已被使用");
        }

        String codeChallenge = jwt.getClaimAsString("code_challenge");
        String codeChallengeMethod = jwt.getClaimAsString("code_challenge_method");

        boolean remember = body.remember() != null ? body.remember() : true;
        Set<String> scopes = OpenApiClientRules.parseScopes(scope);
        consentService.record(principal.userId(), clientId, scopes, remember);

        OAuth2AuthorizationCodeService.CodeContext ctx = new OAuth2AuthorizationCodeService.CodeContext(
                principal.userId(), principal.username(), principal.tenantId(), principal.tokenVersion(),
                principal.permissions(), principal.roles(), clientId, scope, redirectUri,
                codeChallenge, codeChallengeMethod);
        String code = codeService.issue(clientId, redirectUri, ctx);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", code);
        resp.put("redirect_uri", redirectUri);
        if (!state.isEmpty()) {
            resp.put("state", state);
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(resp);
    }

    /** 原子消费 jti（首次返回 true），按过期时间清理；达上限时撤回本次占位并 fail-closed 拒绝。 */
    private boolean consumeJti(String jti, long expiresAt) {
        long now = System.currentTimeMillis();
        consumedJtis.entrySet().removeIf(e -> e.getValue() <= now);
        if (consumedJtis.putIfAbsent(jti, expiresAt) != null) {
            return false;
        }
        if (consumedJtis.size() > MAX_CONSUMED_JTIS) {
            // 不可删除本次占位：删除会让正在处理的 consent_token 恢复可重放
            consumedJtis.remove(jti, expiresAt);
            return false;
        }
        return true;
    }

    private static CurrentPrincipal currentPrincipal() {
        return OAuth2EndpointSupport.currentPrincipal();
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String code, String desc) {
        return OAuth2EndpointSupport.error(status, code, desc);
    }
}
