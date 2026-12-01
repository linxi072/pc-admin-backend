package com.acme.scaffold.security.online;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.security.jwt.JwtProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 在线会话过滤器（OnlineSessionFilter）回归测试：
 * 会话状态校验（下线即 401）、fail-open 立场（无会话行/DB 异常放行）、
 * 无设备头跳过、心跳节流与心跳失败不阻断。
 */
class OnlineSessionFilterTest {

    private static final String DEVICE = "device-1";

    private OnlineSessionDataPort port;
    private FilterChain chain;
    private OnlineSessionFilter filter;

    @BeforeEach
    void setUp() {
        port = mock(OnlineSessionDataPort.class);
        chain = mock(FilterChain.class);
        // 镜像生产环境 Spring Boot 注入的 ObjectMapper：注册 JSR310 模块，
        // 否则 Result.timestamp（Instant）序列化抛异常，触发 fail-open 放行而非 401
        ObjectMapper objectMapper = new ObjectMapper();
        objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        filter = new OnlineSessionFilter(port, new JwtProperties(), objectMapper);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void unauthenticatedRequestShouldPassThroughWithoutSessionLookup() throws Exception {
        MockHttpServletResponse resp = doFilter(request(DEVICE));

        chainProceeded(resp);
        verifyNoInteractions(port);
    }

    @Test
    void requestWithoutDeviceIdShouldSkipValidationAndHeartbeat() throws Exception {
        loginAs();
        MockHttpServletResponse resp = doFilter(request(null));

        chainProceeded(resp);
        verifyNoInteractions(port);
    }

    @Test
    void offlineSessionShouldReturn401AndStopChain() throws Exception {
        loginAs();
        when(port.sessionState(42L, DEVICE)).thenReturn(Boolean.FALSE);

        MockHttpServletResponse resp = doFilter(request(DEVICE));

        assertEquals(401, resp.getStatus());
        String body = resp.getContentAsString();
        assertTrue(body.contains("AUTH_005"), "响应体应含 TOKEN_REVOKED 错误码，实际：" + body);
        assertTrue(body.contains("会话已失效"));
        verify(chain, never()).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        verify(port, never()).touch(anyLong(), anyString());
    }

    @Test
    void onlineSessionShouldProceedAndTouchHeartbeat() throws Exception {
        loginAs();
        when(port.sessionState(42L, DEVICE)).thenReturn(Boolean.TRUE);

        MockHttpServletResponse resp = doFilter(request(DEVICE));

        chainProceeded(resp);
        verify(port).touch(42L, DEVICE);
    }

    @Test
    void missingSessionRowShouldFailOpen() throws Exception {
        loginAs();
        when(port.sessionState(42L, DEVICE)).thenReturn(null);

        MockHttpServletResponse resp = doFilter(request(DEVICE));

        chainProceeded(resp);
        verify(port).touch(42L, DEVICE);
    }

    @Test
    void sessionLookupFailureShouldFailOpen() throws Exception {
        loginAs();
        when(port.sessionState(42L, DEVICE)).thenThrow(new IllegalStateException("db down"));

        MockHttpServletResponse resp = doFilter(request(DEVICE));

        chainProceeded(resp);
    }

    @Test
    void heartbeatShouldBeThrottledWithinInterval() throws Exception {
        loginAs();
        when(port.sessionState(42L, DEVICE)).thenReturn(Boolean.TRUE);

        doFilter(request(DEVICE));
        doFilter(request(DEVICE));
        doFilter(request(DEVICE));

        verify(chain, times(3)).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        verify(port, times(1)).touch(42L, DEVICE);
    }

    @Test
    void heartbeatWriteFailureShouldNotBlockRequest() throws Exception {
        loginAs();
        when(port.sessionState(42L, DEVICE)).thenReturn(Boolean.TRUE);
        org.mockito.Mockito.doThrow(new IllegalStateException("touch failed"))
                .when(port).touch(42L, DEVICE);

        MockHttpServletResponse resp = doFilter(request(DEVICE));

        chainProceeded(resp);
    }

    private static void loginAs() {
        CurrentPrincipal principal = new CurrentPrincipal(42L, "alice", "Alice", 7L,
                "admin-web", 1, Set.of("USER"), Set.of("system:user:list"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private static MockHttpServletRequest request(String deviceId) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/system/user/page");
        if (deviceId != null) {
            req.addHeader("X-Device-Id", deviceId);
        }
        return req;
    }

    private MockHttpServletResponse doFilter(MockHttpServletRequest req) throws Exception {
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter.doFilter(req, resp, chain);
        return resp;
    }

    private void chainProceeded(MockHttpServletResponse resp) throws Exception {
        assertEquals(200, resp.getStatus());
        verify(chain, org.mockito.Mockito.times(1))
                .doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }
}
