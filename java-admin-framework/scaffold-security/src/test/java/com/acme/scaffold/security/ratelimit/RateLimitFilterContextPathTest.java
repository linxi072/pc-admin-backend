package com.acme.scaffold.security.ratelimit;

import com.acme.scaffold.common.web.ClientIpResolver;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 上下文路径下认证端点限流不失效的回归。 */
class RateLimitFilterContextPathTest {

    @Test
    void loginBehindContextPathIsStillRateLimited() throws Exception {
        String[] keys = new String[1];
        RateLimiter limiter = new RateLimiter() {
            @Override
            public boolean tryAcquire(String key, int max, int windowSeconds) {
                keys[0] = key;
                return false;
            }

            @Override
            public boolean tryAcquire(String key, int max, int windowSeconds, long nowMillis) {
                return tryAcquire(key, max, windowSeconds);
            }

            @Override
            public int currentCount(String key) {
                return 0;
            }
        };
        RateLimitFilter filter = new RateLimitFilter(limiter, new ClientIpResolver(0));

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/ctx/api/auth/login");
        request.setContextPath("/ctx");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] chainCalled = {false};
        FilterChain chain = (req, res) -> chainCalled[0] = true;

        filter.doFilter(request, response, chain);

        assertEquals(429, response.getStatus());
        assertEquals(false, chainCalled[0]);
        assertTrue(keys[0] != null && keys[0].startsWith("login:"), "应命中登录限流键，实际=" + keys[0]);
    }
}
