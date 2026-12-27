package com.acme.scaffold.security.oauth2;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.security.oauth2.OAuth2ClientDataPort;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;

import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * OAuth2 令牌自省端点（RFC 7662 {@code POST /oauth2/introspect}）。
 *
 * <p>调用方须认证：携带合法 Bearer 令牌（自身 token）或 {@code client_id/client_secret}
 * （Basic 头）。端点本身加入 {@code SecurityConfig#BASE_PUBLIC_API}（匿名可到达），
 * 由本控制器内部完成调用方鉴权，与 {@code /oauth2/token} 同口径。</p>
 *
 * <p>被自省的 {@code token} 经复合解码器（HS256 + RS256）解码；解码成功且未过期即
 * {@code active=true} 并附带声明，否则返回 {@code {"active":false}}（RFC 要求自省失败返回 200 + active=false，
 * 而非 401）。</p>
 */
@RestController
@RequestMapping("/oauth2")
public class OAuth2IntrospectionEndpoint {

    private final JwtDecoder decoder;
    private final OAuth2ClientDataPort clientPort;
    private final OAuth2TokenRegistry tokenRegistry;

    public OAuth2IntrospectionEndpoint(JwtDecoder decoder, OAuth2ClientDataPort clientPort,
                                       OAuth2TokenRegistry tokenRegistry) {
        this.decoder = decoder;
        this.clientPort = clientPort;
        this.tokenRegistry = tokenRegistry;
    }

    @PostMapping(value = "/introspect", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Map<String, Object>> introspect(
            @RequestParam(name = "token", required = false) String token,
            @RequestHeader(value = "Authorization", required = false) String authorization) {

        if (!callerAuthorized(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", "invalid_client", "error_description", "调用方未认证"));
        }

        if (token == null || token.isBlank()) {
            return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", "invalid_request", "error_description", "token 必填"));
        }

        try {
            Jwt jwt = decoder.decode(token);
            String jti = jwt.getClaimAsString("jti");
            if (jti != null && tokenRegistry.isRevoked(jti)) {
                return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                        .body(OAuth2IntrospectRules.inactive());
            }
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(OAuth2IntrospectRules.buildResponse(jwt));
        } catch (JwtException e) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(OAuth2IntrospectRules.inactive());
        }
    }

    /** 调用方鉴权：Basic 客户端凭证，或具备客户端身份/SCOPE_introspect 的 Bearer 令牌。 */
    private boolean callerAuthorized(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return false;
        }
        if (authorization.startsWith("Bearer ")) {
            try {
                Jwt caller = decoder.decode(authorization.substring(7).trim());
                String scope = caller.getClaimAsString("scope");
                // scope 声明为原始 scope 列表（如 "read introspect"），SCOPE_ 前缀只在鉴权转换后出现。
                boolean hasIntrospectScope = false;
                if (scope != null) {
                    for (String item : scope.split("[,;\\s]+")) {
                        if ("introspect".equals(item) || "SCOPE_introspect".equals(item)) {
                            hasIntrospectScope = true;
                            break;
                        }
                    }
                }
                String clientId = caller.getClaimAsString("client_id");
                boolean clientCredentials = clientId != null && clientId.equals(caller.getSubject());
                return hasIntrospectScope || clientCredentials;
            } catch (JwtException e) {
                return false;
            }
        }
        if (authorization.startsWith("Basic ")) {
            String decoded;
            try {
                decoded = new String(Base64.getDecoder().decode(authorization.substring(6)),
                        StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return false;
            }
            int idx = decoded.indexOf(':');
            if (idx < 0) {
                return false;
            }
            try {
                clientPort.authenticate(decoded.substring(0, idx), decoded.substring(idx + 1));
                return true;
            } catch (BusinessException e) {
                return false;
            }
        }
        return false;
    }
}
