package com.acme.scaffold.common.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 客户端真实 IP 解析回归：按可信代理跳数取 XFF，不受客户端伪造前缀影响。 */
class ClientIpResolverTest {

    @Test
    void untrustedModeIgnoresForwardedHeader() {
        MockHttpServletRequest request = request("10.0.0.2", "203.0.113.7");
        assertEquals("10.0.0.2", ClientIpResolver.resolve(request, 0));
    }

    @Test
    void singleProxyTakesRightmostHopEvenWhenHeaderDoesNotContainRemoteAddr() {
        // 典型 Nginx：$proxy_add_x_forwarded_for 追加真实客户端，remoteAddr 是 Nginx 自身，
        // 因而 XFF 末跳与 remoteAddr 不相等，不能用二者相等来判定链路可信。
        MockHttpServletRequest request = request("10.0.0.2", "6.6.6.6, 203.0.113.7:4321");
        assertEquals("203.0.113.7", ClientIpResolver.resolve(request, 1));
    }

    @Test
    void multiProxySkipsConfiguredTrustedHops() {
        MockHttpServletRequest request = request("10.0.0.2", "1.1.1.1, 203.0.113.7, 10.0.0.3");
        assertEquals("203.0.113.7", ClientIpResolver.resolve(request, 2));
    }

    @Test
    void tooFewHopsOrNoContextFallsBackSafely() {
        MockHttpServletRequest request = request("10.0.0.2", "203.0.113.7");
        assertEquals("10.0.0.2", ClientIpResolver.resolve(request, 2));
        assertEquals(ClientIpResolver.UNKNOWN, ClientIpResolver.resolve(null, 1));
        assertEquals("10.0.0.2", ClientIpResolver.resolve(request("10.0.0.2", null), 1));
    }

    private static MockHttpServletRequest request(String remoteAddr, String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) {
            request.addHeader(ClientIpResolver.HEADER_X_FORWARDED_FOR, forwardedFor);
        }
        return request;
    }
}
