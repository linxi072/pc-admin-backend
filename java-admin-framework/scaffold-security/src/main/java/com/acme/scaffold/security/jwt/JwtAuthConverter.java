package com.acme.scaffold.security.jwt;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.security.oauth2.OAuth2TokenTypes;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * 将 JWT 转换为 Authentication，principal 直接承载 {@link CurrentPrincipal}，便于业务/审计取用。
 * 权限码映射为 SimpleGrantedAuthority，供 {@code @PreAuthorize("hasAuthority('system:user:read')")} 使用。
 *
 * <p><b>算法无关</b>：不再用密钥重解原始 token（旧实现仅支持 HS256），直接读取已由解码器
 * 校验过的 {@link Jwt} 对象声明。subject 为纯数字时视为登录用户（userId=该值）；非数字
 * （如 OAuth2 client_credentials 的 sub=client_id）时 userId=null、username 回落 clientId，
 * 并把 scope 声明映射为 {@code SCOPE_<scope>} 权限，供 {@code hasAuthority('SCOPE_read')} 使用。</p>
 */
@Component
public class JwtAuthConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        // 纵深防御：显式带 token_use 但非访问令牌的 JWT 不建立认证（如授权码 / consent_token）。
        // 缺失该声明的历史登录令牌继续兼容。
        String tokenUse = jwt.getClaimAsString(OAuth2TokenTypes.CLAIM_TOKEN_USE);
        if (tokenUse != null && !OAuth2TokenTypes.ACCESS_TOKEN.equals(tokenUse)) {
            return null;
        }
        String clientId = jwt.getClaimAsString("clientId");
        if (clientId == null || clientId.isBlank()) {
            clientId = jwt.getClaimAsString("client_id");
        }
        String subject = jwt.getSubject();
        Long userId;
        String username;
        if (subject != null && subject.matches("\\d+")) {
            userId = Long.valueOf(subject);
            username = jwt.getClaimAsString("username");
            if (username == null) {
                username = "";
            }
        } else {
            // 非数字 subject：OAuth2 客户端令牌（sub=client_id），无用户身份
            username = clientId != null && !clientId.isBlank() ? clientId : (subject != null ? subject : "");
            userId = null;
        }

        String authoritiesStr = jwt.getClaimAsString("authorities");
        String rolesStr = jwt.getClaimAsString("roles");
        String scopeStr = jwt.getClaimAsString("scope");

        Set<String> authorities = new HashSet<>();
        if (authoritiesStr != null) {
            authorities.addAll(split(authoritiesStr));
        }
        if (scopeStr != null) {
            for (String s : scopeStr.trim().split("[,;\\s]+")) {
                if (!s.isEmpty()) {
                    authorities.add("SCOPE_" + s);
                }
            }
        }
        Set<String> roles = split(rolesStr);

        // JWT 数值声明解码后为 Long（Nimbus/Jackson 将 JSON 整数解析为 Long），
        // 不可直接以 (Integer) 强转，否则触发 ClassCastException 使所有鉴权请求 500。
        // 统一按 Number 取值再 intValue()，缺失或非数值回落为 1（兼容历史 token）。
        Object tokenVersionClaim = jwt.getClaim("tokenVersion");
        Integer tokenVersion = tokenVersionClaim instanceof Number n ? n.intValue() : 1;

        // 租户声明 tid（与 TenantProperties.claimName 一致）：旧令牌缺失时回落平台租户 0，
        // 新令牌由 JwtProvider 签发时写入登录主体的 tenantId，避免租户隔离对全部 JWT 失效
        Object tenantClaim = jwt.getClaim("tid");
        Long tenantId;
        if (tenantClaim instanceof Number n) {
            tenantId = n.longValue();
        } else if (tenantClaim instanceof String s && s.matches("\\d+")) {
            tenantId = Long.valueOf(s);
        } else {
            tenantId = 0L;
        }

        CurrentPrincipal principal = new CurrentPrincipal(
                userId, username, username, tenantId, clientId, tokenVersion, roles, authorities);
        List<GrantedAuthority> auths = authorities.stream()
                .map(SimpleGrantedAuthority::new)
                .collect(Collectors.toList());
        return new UsernamePasswordAuthenticationToken(principal, jwt, auths);
    }

    private static Set<String> split(String s) {
        if (s == null || s.isBlank()) {
            return new HashSet<>();
        }
        return Arrays.stream(s.split(",")).map(String::trim).filter(t -> !t.isEmpty()).collect(Collectors.toSet());
    }
}
