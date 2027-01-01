package com.acme.scaffold.monitor.alert.rules;

import com.acme.scaffold.monitor.entity.AlertRuleDO;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 告警规则 WEBHOOK 出站 SSRF 边界回归。 */
class AlertRuleRulesTest {

    @Test
    void rejectsUnsafeWebhookUrls() {
        String[] unsafe = {
                "file:///etc/passwd",
                "gopher://127.0.0.1:6379/_INFO",
                "http://localhost:8080/hook",
                "http://127.0.0.1/hook",
                "http://169.254.169.254/latest/meta-data/",
                "http://10.0.0.1/hook",
                "http://172.16.5.1/hook",
                "http://192.168.1.10/hook",
                "http://[::1]/hook",
                "http://[::ffff:127.0.0.1]/hook",
                "http://service.internal/hook",
                "http://user:pass@example.com/hook",
                "http://example.com:0/hook",
                "https://example.com\n/hook"
        };
        for (String url : unsafe) {
            assertFalse(AlertRuleRules.isValidWebhookUrl(url), "应拒绝不安全地址: " + url);
        }
    }

    @Test
    void acceptsPublicWebhookUrls() {
        assertTrue(AlertRuleRules.isValidWebhookUrl("https://hooks.example.com/alert"));
        assertTrue(AlertRuleRules.isValidWebhookUrl("http://example.com:8443/alert?token=abc"));
        assertTrue(AlertRuleRules.isValidWebhookUrl("https://8.8.8.8/alert"));
    }

    @Test
    void validateRejectsInternalWebhookConfig() throws Exception {
        AlertRuleDO rule = validRule();
        rule.setChannelConfig("http://169.254.169.254/latest/meta-data/");
        List<String> errs = AlertRuleRules.validate(rule);
        assertEquals(1, errs.size());
        assertTrue(errs.get(0).contains("WEBHOOK 地址"));

        rule.setChannelConfig("https://hooks.example.com/alert");
        assertTrue(AlertRuleRules.validate(rule).isEmpty());
    }

    @Test
    void detectsNonPublicAddresses() throws Exception {
        assertFalse(AlertRuleRules.isPublicAddress(InetAddress.getByName("127.0.0.1")));
        assertFalse(AlertRuleRules.isPublicAddress(InetAddress.getByName("10.1.2.3")));
        assertFalse(AlertRuleRules.isPublicAddress(InetAddress.getByName("169.254.169.254")));
        assertFalse(AlertRuleRules.isPublicAddress(InetAddress.getByName("192.168.0.1")));
        assertFalse(AlertRuleRules.isPublicAddress(InetAddress.getByName("::1")));
        assertFalse(AlertRuleRules.isPublicAddress(InetAddress.getByName("fc00::1")));
        assertFalse(AlertRuleRules.isPublicAddress(InetAddress.getByName("::ffff:127.0.0.1")));
        assertTrue(AlertRuleRules.isPublicAddress(InetAddress.getByName("8.8.8.8")));
        assertTrue(AlertRuleRules.isPublicAddress(InetAddress.getByName("2001:4860:4860::8888")));
    }

    @Test
    void enumParsingShouldBeLocaleIndependent() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("tr", "TR"));
            assertEquals(AlertRuleRules.Severity.INFO, AlertRuleRules.parseSeverity("info"));
            assertEquals(AlertRuleRules.ChannelType.INBOX, AlertRuleRules.parseChannelType("inbox"));
            assertEquals(AlertRuleRules.MetricKey.CPU_USAGE, AlertRuleRules.parseMetricKey("cpu_usage"));
        } finally {
            Locale.setDefault(original);
        }
    }

    private AlertRuleDO validRule() {
        AlertRuleDO d = new AlertRuleDO();
        d.setRuleName("CPU 高负载");
        d.setMetricKey("CPU_USAGE");
        d.setComparator("GT");
        d.setThreshold(new BigDecimal("80"));
        d.setSeverity("WARNING");
        d.setChannelType("WEBHOOK");
        d.setChannelConfig("https://hooks.example.com/alert");
        d.setConsecutiveCount(1);
        d.setForDurationSec(0);
        return d;
    }
}
