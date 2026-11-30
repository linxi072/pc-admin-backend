package com.acme.scaffold.common.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 客户端真实 IP 解析回归：可信跳数自右向左取值与伪造链路回落（防限流键绕过/审计污染）。 */
class ClientIpResolverTest {

    private static HttpServletRequest request(String remoteAddr, String xff) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getRemoteAddr()).thenReturn(remoteAddr);
        when(req.getHeader(ClientIpResolver.HEADER_X_FORWARDED_FOR)).thenReturn(xff);
        return req;
    }

    @Test
    void nullRequestShouldFallBackToUnknown() {
        assertEquals(ClientIpResolver.UNKNOWN, ClientIpResolver.resolve(null, 1));
        assertEquals(ClientIpResolver.UNKNOWN, new ClientIpResolver(1).resolve(null));
    }

    @Test
    void zeroTrustedProxyShouldIgnoreXffEntirely() {
        // 应用直连公网：XFF 由客户端任意伪造，完全不采信
        assertEquals("10.0.0.9",
                ClientIpResolver.resolve(request("10.0.0.9", "1.2.3.4, 5.6.7.8"), 0));
    }

    @Test
    void singleProxyShouldTakeLastXffHop() {
        // 真实链路：客户端 1.2.3.4 → Nginx（remoteAddr=10.0.0.1）；取 XFF 末段
        assertEquals("1.2.3.4",
                ClientIpResolver.resolve(request("10.0.0.1", "1.2.3.4"), 1));
        // 两级代理链：XFF = client, proxy1；remoteAddr = proxy2（不入 XFF）；
        // 右侧 2 跳均为可信代理，客户端取首段
        assertEquals("1.2.3.4",
                ClientIpResolver.resolve(request("10.0.0.2", "1.2.3.4, 5.6.7.8"), 2));
    }

    @Test
    void spoofedLongChainShouldFallBackToRemoteAddr() {
        // 客户端伪造超长 XFF，实际跳数少于配置：判定链路不可信，宁可取代理地址也不采信伪造值
        assertEquals("10.0.0.1",
                ClientIpResolver.resolve(request("10.0.0.1", "9.9.9.9, 8.8.8.8"), 3));
        // 空白 XFF 视为无链路
        assertEquals("10.0.0.1", ClientIpResolver.resolve(request("10.0.0.1", " "), 1));
        assertEquals("10.0.0.1", ClientIpResolver.resolve(request("10.0.0.1", null), 1));
    }

    @Test
    void normalizeShouldStripPortAndIpv6Brackets() {
        assertEquals("1.2.3.4", ClientIpResolver.normalize("1.2.3.4:5678"), "IPv4 尾随端口剥离");
        assertEquals("::1", ClientIpResolver.normalize("[::1]:8080"), "IPv6 方括号与端口剥离");
        assertEquals("::1", ClientIpResolver.normalize("[::1]"));
        assertEquals("::1", ClientIpResolver.normalize("::1"), "IPv6 原文多冒号保持不动");
        assertEquals("2001:db8::1", ClientIpResolver.normalize("2001:db8::1"));
        assertEquals("", ClientIpResolver.normalize("   "));
        assertEquals("", ClientIpResolver.normalize(null));
    }

    @Test
    void splitHopsShouldDropEmptySegmentsAndTrim() {
        assertTrue(ClientIpResolver.splitHops("1.2.3.4, , 5.6.7.8")
                .equals(java.util.List.of("1.2.3.4", "5.6.7.8")));
        assertTrue(ClientIpResolver.splitHops(null).isEmpty());
    }

    @Test
    void negativeTrustedProxyCountShouldBeTreatedAsZero() {
        ClientIpResolver resolver = new ClientIpResolver(-3);
        assertEquals("10.0.0.9", resolver.resolve(request("10.0.0.9", "1.2.3.4")));
    }
}
