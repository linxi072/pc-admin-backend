package com.acme.scaffold.monitor.alert.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.monitor.alert.rules.AlertWebhookTargetRules.HostResolver;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 告警出站 Webhook 目标校验（SSRF 防护）纯函数回归。
 *
 * <p>覆盖口径：scheme 白名单、内网/保留地址拦截（回环/私网三段/链路本地/IPv6 ULA/组播/任意地址）、
 * DNS 解析到内网地址的拦截（桩解析器）、解析失败 fail-closed、逃生口 allowPrivateNetwork。</p>
 */
class AlertWebhookTargetRulesTest {

    /** 桩解析器：按主机名字面返回预置地址；未预置的抛 UnknownHostException（fail-closed 路径）。 */
    private static HostResolver resolverOf(String... addresses) {
        return host -> {
            InetAddress[] result = new InetAddress[addresses.length];
            for (int i = 0; i < addresses.length; i++) {
                result[i] = InetAddress.getByAddress(host,
                        InetAddress.getByName(addresses[i]).getAddress());
            }
            return result;
        };
    }

    private static HostResolver unresolvable() {
        return host -> {
            throw new UnknownHostException(host);
        };
    }

    @Test
    void loopbackAndPrivateRangesShouldBeRejected() {
        for (String url : new String[]{
                "http://127.0.0.1:9090/hook", "http://localhost/hook",
                "http://10.1.2.3/hook", "http://172.16.0.9/hook", "http://172.31.255.1/hook",
                "http://192.168.1.1/hook", "http://169.254.169.254/latest/meta-data",
                "http://0.0.0.0/hook"}) {
            List<String> errors = AlertWebhookTargetRules.validate(
                    url, false, resolverOf(hostOf(url)));
            assertFalse(errors.isEmpty(), "应拒绝内网目标: " + url);
        }
    }

    @Test
    void ipv6LoopbackAndUlaShouldBeRejected() {
        assertFalse(AlertWebhookTargetRules.validate(
                "http://[::1]/hook", false, resolverOf("0:0:0:0:0:0:0:1")).isEmpty());
        assertFalse(AlertWebhookTargetRules.validate(
                "http://[fc00::1]/hook", false, resolverOf("fc00::1")).isEmpty());
        assertFalse(AlertWebhookTargetRules.validate(
                "http://[fd12::9]/hook", false, resolverOf("fd12::9")).isEmpty());
    }

    @Test
    void publicLiteralIpShouldPass() {
        // 203.0.113.0/24 文档保留段（非内网段），避免单测触网
        assertTrue(AlertWebhookTargetRules.validate(
                "http://203.0.113.10/hook", false, resolverOf("203.0.113.10")).isEmpty());
    }

    @Test
    void hostnameResolvingToPrivateShouldBeRejected() {
        List<String> errors = AlertWebhookTargetRules.validate(
                "https://hooks.example.com/alert", false, resolverOf("10.0.0.8"));
        assertFalse(errors.isEmpty());
        assertTrue(errors.get(0).contains("内网"));
    }

    @Test
    void unresolvableHostShouldFailClosed() {
        assertFalse(AlertWebhookTargetRules.validate(
                "https://no-such-host.example.com/alert", false, unresolvable()).isEmpty());
    }

    @Test
    void nonHttpSchemeShouldBeRejected() {
        // file:// 既有 scheme 错误（无 http/https）也缺主机名，必有错误
        assertFalse(AlertWebhookTargetRules.validate("file:///etc/passwd", false, unresolvable()).isEmpty());
        assertFalse(AlertWebhookTargetRules.validate(
                "ftp://203.0.113.10/x", false, resolverOf("203.0.113.10")).isEmpty());
    }

    @Test
    void malformedUrlShouldBeRejected() {
        assertFalse(AlertWebhookTargetRules.validate("not a url", false, unresolvable()).isEmpty());
        assertFalse(AlertWebhookTargetRules.validate("", false, unresolvable()).isEmpty());
        assertFalse(AlertWebhookTargetRules.validate(null, false, unresolvable()).isEmpty());
    }

    @Test
    void allowPrivateNetworkShouldBypassInternalChecks() {
        assertTrue(AlertWebhookTargetRules.validate(
                "http://192.168.1.1/hook", true, unresolvable()).isEmpty());
    }

    @Test
    void privateAddressPredicateShouldCoverRepresentatives() throws Exception {
        for (String ip : new String[]{"127.0.0.1", "10.9.9.9", "192.168.0.1", "172.16.5.5",
                "169.254.1.1", "0.0.0.0", "::1", "fc00::1", "fe80::1", "ff02::1"}) {
            assertTrue(AlertWebhookTargetRules.isPrivateAddress(InetAddress.getByName(ip)), ip);
        }
        assertFalse(AlertWebhookTargetRules.isPrivateAddress(InetAddress.getByName("203.0.113.10")));
    }

    private static String hostOf(String url) {
        // 桩解析器按 host 名字面包装地址；此处目标均为字面 IP，host 即 IP 串
        return url.replaceFirst("^https?://", "").replaceAll("[/:].*$", "");
    }
}
