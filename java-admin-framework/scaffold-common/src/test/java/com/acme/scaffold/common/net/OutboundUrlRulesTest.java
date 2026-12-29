package com.acme.scaffold.common.net;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 出站 URL 公共安全规则回归（告警与通知共用）。 */
class OutboundUrlRulesTest {

    @Test
    void staticValidationBlocksInternalTargets() throws Exception {
        assertFalse(OutboundUrlRules.isValidWebhookUrl(null));
        assertFalse(OutboundUrlRules.isValidWebhookUrl(""));
        assertFalse(OutboundUrlRules.isValidWebhookUrl("file:///etc/passwd"));
        assertFalse(OutboundUrlRules.isValidWebhookUrl("http://127.0.0.1/hook"));
        assertFalse(OutboundUrlRules.isValidWebhookUrl("http://169.254.169.254/latest/meta-data/"));
        assertFalse(OutboundUrlRules.isValidWebhookUrl("http://localhost/hook"));
        assertFalse(OutboundUrlRules.isValidWebhookUrl("http://robot.internal/hook"));
        assertFalse(OutboundUrlRules.isValidWebhookUrl("https://u:p@example.com/hook"));
        assertFalse(OutboundUrlRules.isValidWebhookUrl("https://[::ffff:10.0.0.1]/hook"));
        assertTrue(OutboundUrlRules.isValidWebhookUrl("https://hooks.example.com/alert"));
        assertTrue(OutboundUrlRules.isValidWebhookUrl("https://8.8.8.8/alert"));
    }

    @Test
    void ipClassificationBlocksReservedRanges() throws Exception {
        assertFalse(OutboundUrlRules.isPublicAddress(InetAddress.getByName("127.0.0.1")));
        assertFalse(OutboundUrlRules.isPublicAddress(InetAddress.getByName("100.64.0.1")));
        assertFalse(OutboundUrlRules.isPublicAddress(InetAddress.getByName("169.254.169.254")));
        assertFalse(OutboundUrlRules.isPublicAddress(InetAddress.getByName("fc00::1")));
        assertFalse(OutboundUrlRules.isPublicAddress(InetAddress.getByName("::ffff:192.168.1.1")));
        assertTrue(OutboundUrlRules.isPublicAddress(InetAddress.getByName("1.1.1.1")));
    }
}
