package com.acme.scaffold.security.ratelimit;

import com.acme.scaffold.common.web.ClientIpResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 认证接口限流过滤器：针对 {@code /api/auth/login} 与 {@code /api/auth/refresh} 按客户端 IP 限流，
 * 防暴力破解与重放。超出阈值返回 429（JSON 体）。其余接口不限制。
 *
 * <p>阈值当前为常量（{@link #MAX_PER_WINDOW} / {@link #WINDOW_SECONDS}），后续可外置到配置。
 * 单实例内存计数；多实例部署建议替换为 Redis 共享计数。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final int MAX_PER_WINDOW = 10;
    private static final int WINDOW_SECONDS = 60;

    private final RateLimiter rateLimiter;
    private final ClientIpResolver clientIpResolver;

    /**
     * @param rateLimiter    共享限流器（默认 Redis 分布式，不可用时 fail-open 回落本地），
     *                       与 {@link RateLimitAspect} 共用同一计数后端
     * @param clientIpResolver 全局 IP 解析器（与审计/方法级限流同一可信代理口径）
     */
    public RateLimitFilter(RateLimiter rateLimiter, ClientIpResolver clientIpResolver) {
        this.rateLimiter = rateLimiter;
        this.clientIpResolver = clientIpResolver;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String uri = request.getRequestURI();
        String method = request.getMethod();
        boolean post = "POST".equals(method);
        boolean captchaEndpoint = "/api/auth/captcha".equals(uri) && "GET".equals(method);
        boolean authEndpoint = captchaEndpoint
                || ("/api/auth/login".equals(uri) && post)
                || ("/api/auth/refresh".equals(uri) && post)
                // 忘记密码自助重置：按用户名+手机号/邮箱核验，与登录同阈值限流防撞库
                || ("/api/auth/forgot-password".equals(uri) && post)
                // 修改密码：凭「用户名 + 原密码」即可调用，同样是口令爆破面
                || ("/api/auth/change-password".equals(uri) && post)
                // OAuth2 令牌端点：password / authorization_code 授权均在此换票，必须纳入限流，
                // 否则可绕过登录侧的验证码与登录限流策略
                || ("/oauth2/token".equals(uri) && post);
        if (authEndpoint) {
            // OAuth2 端点按 client_id + IP 双维度限流，避免多客户端共用同一 IP 配额互相挤占；
            // 匿名验证码端点单独按 IP 计数，避免与登录共享配额
            String key = captchaEndpoint ? "captcha:" + clientIp(request)
                    : "/oauth2/token".equals(uri) ? "oauth2:" + clientId(request) + ":" + clientIp(request)
                    : "login:" + clientIp(request);
            if (!rateLimiter.tryAcquire(key, MAX_PER_WINDOW, WINDOW_SECONDS)) {
                response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"code\":\"AUTH_010\",\"message\":\"请求过于频繁，请稍后再试\"}");
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    /**
     * 取 OAuth2 客户端标识（优先表单参数 {@code client_id}，其次 Basic 认证头的前半段），
     * 用于把令牌端点的限流键细化到客户端维度。
     */
    private String clientId(HttpServletRequest request) {
        String clientId = request.getParameter("client_id");
        if (clientId != null && !clientId.isBlank()) {
            return clientId;
        }
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.startsWith("Basic ")) {
            try {
                String decoded = new String(java.util.Base64.getDecoder().decode(authorization.substring(6)),
                        java.nio.charset.StandardCharsets.UTF_8);
                int idx = decoded.indexOf(':');
                if (idx > 0) {
                    return decoded.substring(0, idx);
                }
            } catch (IllegalArgumentException ignored) {
                // 畸形 Basic 头：退化为匿名键，由令牌端点自身返回 invalid_client
            }
        }
        return "anonymous";
    }

    /**
     * 取客户端真实 IP：经 {@link ClientIpResolver} 自右向左跳过可信代理跳数后取值，
     * 不采信客户端伪造的 {@code X-Forwarded-For} 首段（否则限流可被无限换键绕过）。
     */
    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.resolve(request);
    }
}
