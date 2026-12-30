package com.acme.scaffold.security.jwt;

import com.acme.scaffold.realtime.port.HandshakeTokenAuthenticator;
import com.acme.scaffold.security.oauth2.OAuth2TokenTypes;
import com.acme.scaffold.security.token.service.TokenVersionService;
import io.jsonwebtoken.Claims;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 基于 JWT 的 WebSocket 握手鉴权适配器：实现 realtime 模块的 {@link HandshakeTokenAuthenticator} 端口。
 *
 * <p>在签名/过期校验之外，补齐全链路一致的撤销语义：拒绝非访问令牌用途
 * （{@code token_use}）、数值 subject 以外的客户端令牌，以及 {@code tokenVersion}
 * 落后于库中当前版本的旧凭证（登出/改密/权限变更后立即失效）。</p>
 *
 * <p>解析或版本校验失败统一返回 {@code null} 由握手方拒绝，不向客户端泄露失败原因；
 * 版本查询遇 DB 异常时按 HTTP 侧 {@code TokenVersionVerifier} 同口径 fail-open 放行，
 * 避免基础设施抖动表现为全站实时断连。</p>
 */
@Slf4j
@Component
public class JwtHandshakeAuthenticator implements HandshakeTokenAuthenticator {

    private final JwtProvider jwtProvider;
    private final TokenVersionService tokenVersionService;

    public JwtHandshakeAuthenticator(JwtProvider jwtProvider, TokenVersionService tokenVersionService) {
        this.jwtProvider = jwtProvider;
        this.tokenVersionService = tokenVersionService;
    }

    @Override
    public Long resolveUserId(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            Claims claims = jwtProvider.parse(token);
            Object tokenUse = claims.get(OAuth2TokenTypes.CLAIM_TOKEN_USE);
            if (tokenUse != null && !OAuth2TokenTypes.ACCESS_TOKEN.equals(tokenUse)) {
                log.debug("WebSocket 握手令牌用途不是访问令牌");
                return null;
            }
            String subject = claims.getSubject();
            if (subject == null || !subject.matches("\\d+")) {
                return null;
            }
            Long userId = Long.valueOf(subject);
            Object versionClaim = claims.get("tokenVersion");
            Integer claimVersion = versionClaim instanceof Number n ? n.intValue() : null;
            try {
                if (!tokenVersionService.isValid(userId, claimVersion)) {
                    log.debug("WebSocket 握手令牌版本已失效 userId={}", userId);
                    return null;
                }
            } catch (Exception e) {
                log.warn("WebSocket 握手令牌版本校验异常，降级放行 userId={}", userId, e);
            }
            return userId;
        } catch (Exception ex) {
            log.debug("WebSocket 握手令牌解析失败：{}", ex.getMessage());
            return null;
        }
    }
}
