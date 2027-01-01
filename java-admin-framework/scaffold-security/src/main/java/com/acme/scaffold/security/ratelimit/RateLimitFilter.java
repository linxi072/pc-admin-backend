package com.acme.scaffold.security.ratelimit;

import com.acme.scaffold.common.web.ClientIpResolver;
import com.acme.scaffold.common.web.ServletPaths;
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
        // 剥离可配置 context-path，避免部署前缀导致认证端点限流被绕过
        String uri = ServletPaths.withinApplication(request);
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
            // 认证前限流键不得包含客户端可控的 client_id：否则攻击者不断更换 client_id
            // 即可为每个值获取独立配额，绕过登录/令牌端点的防爆破阈值并放大 Redis 键基数；
            // 故 /oauth2/token 与登录端点统一按可信代理解析出的 IP 计数。
            String key = captchaEndpoint ? "captcha:" + clientIp(request)
                    : "/oauth2/token".equals(uri) ? "oauth2:" + clientIp(request)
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
     * 取客户端真实 IP：经 {@link ClientIpResolver} 自右向左跳过可信代理跳数后取值，
     * 不采信客户端伪造的 {@code X-Forwarded-For} 首段（否则限流可被无限换键绕过）。
     */
    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.resolve(request);
    }
}
