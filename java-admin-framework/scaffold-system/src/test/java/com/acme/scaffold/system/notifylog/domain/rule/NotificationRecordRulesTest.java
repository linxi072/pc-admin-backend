package com.acme.scaffold.system.notifylog.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.notification.Channel;
import com.acme.scaffold.common.notification.NotificationMessage;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 通知发送记录纯函数规则回归：筛选归一、摘要折叠、按渠道接收方掩码与计数同源。 */
class NotificationRecordRulesTest {

    private static NotificationMessage msg(Channel ch, List<Long> receiverIds, List<Long> roleIds,
                                           List<Long> orgIds, List<String> emails,
                                           List<String> mobiles, String webhookUrl) {
        return new NotificationMessage(ch, null, null, null, receiverIds, roleIds, orgIds,
                webhookUrl, null, emails, mobiles);
    }

    // ------------------------------------------------------------------
    // 筛选值归一
    // ------------------------------------------------------------------

    @Test
    void normalizeChannelShouldAcceptEnumNamesCaseInsensitively() {
        assertEquals("SMS", NotificationRecordRules.normalizeChannel("sms"));
        assertEquals("IN_APP", NotificationRecordRules.normalizeChannel(" in_app "));
        assertNull(NotificationRecordRules.normalizeChannel("carrier-pigeon"));
        assertNull(NotificationRecordRules.normalizeChannel(null));
    }

    @Test
    void normalizeStatusShouldOnlyAcceptFourLifecycleCodes() {
        assertEquals("SUCCESS", NotificationRecordRules.normalizeStatus("success"));
        assertEquals("SKIPPED", NotificationRecordRules.normalizeStatus("Skipped"));
        assertEquals("DIGEST_PENDING", NotificationRecordRules.normalizeStatus("digest_pending"));
        assertNull(NotificationRecordRules.normalizeStatus("RETRYING"));
        assertNull(NotificationRecordRules.normalizeStatus(" "));
        assertNull(NotificationRecordRules.normalizeStatus(null));
    }

    // ------------------------------------------------------------------
    // 摘要
    // ------------------------------------------------------------------

    @Test
    void summarizeShouldFoldControlCharsAndCapWithEllipsis() {
        assertEquals("a b c", NotificationRecordRules.summarizeTitle("  a\r\nb\t c  "));
        assertEquals("", NotificationRecordRules.summarizeTitle("   "));
        assertEquals("", NotificationRecordRules.summarizeContent(null));
        String longText = "x".repeat(NotificationRecordRules.MAX_CONTENT_LEN + 10);
        String summarized = NotificationRecordRules.summarizeContent(longText);
        assertEquals(NotificationRecordRules.MAX_CONTENT_LEN + 1, summarized.length());
        assertTrue(summarized.endsWith("…"));
    }

    @Test
    void summarizeExtraShouldLimitKeysAndValues() {
        assertEquals("", NotificationRecordRules.summarizeExtra(null));
        assertEquals("", NotificationRecordRules.summarizeExtra(Map.of()));
        String out = NotificationRecordRules.summarizeExtra(Map.of("k", "v".repeat(64)));
        assertEquals("{k=" + "v".repeat(32) + "}", out, "单值须截断为 32 字符");
    }

    // ------------------------------------------------------------------
    // 接收方掩码与计数
    // ------------------------------------------------------------------

    @Test
    void receiversShouldBeMaskedPerChannel() {
        assertEquals("138****8000", NotificationRecordRules.maskMobile("13812348000"));
        assertEquals("138****8000,139****9000",
                NotificationRecordRules.maskMobiles(List.of("13812348000", "  13912349000 ")));
        assertEquals("", NotificationRecordRules.maskMobiles(List.of()));
        assertEquals("z***@example.com",
                NotificationRecordRules.maskEmails(List.of("zhou@example.com")));
        assertEquals("", NotificationRecordRules.maskEmails(null));
        // webhook：query 整体抹除（key/token 均在 query 上）
        assertEquals("https://open.example.com/hooks/notify?***",
                NotificationRecordRules.maskWebhookUrl("https://open.example.com/hooks/notify?key=secret-token"));
        assertEquals("", NotificationRecordRules.maskWebhookUrl(" "));
    }

    @Test
    void idsSummaryShouldFoldBeyondFiveEntries() {
        assertEquals("1,2,3", NotificationRecordRules.idsSummary(List.of(1L, 2L, 3L)));
        assertEquals("1,2,3,4,5,…共8个", NotificationRecordRules.idsSummary(
                List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L)));
        assertEquals("", NotificationRecordRules.idsSummary(List.of()));
    }

    @Test
    void receiverSummaryShouldDispatchByChannel() {
        assertEquals("138****8000", NotificationRecordRules.receiverSummary(
                msg(Channel.SMS, null, null, null, null, List.of("13812348000"), null)));
        assertEquals("z***@example.com", NotificationRecordRules.receiverSummary(
                msg(Channel.EMAIL, null, null, null, List.of("zhou@example.com"), null, null)));
        // IN_APP：仅展示非空维度，全空为「未知」
        assertEquals("用户:1,2；角色:7", NotificationRecordRules.receiverSummary(
                msg(Channel.IN_APP, List.of(1L, 2L), List.of(7L), null, null, null, null)));
        assertEquals("机构:9", NotificationRecordRules.receiverSummary(
                msg(Channel.IN_APP, null, null, List.of(9L), null, null, null)));
        assertEquals("未知", NotificationRecordRules.receiverSummary(
                msg(Channel.IN_APP, null, null, null, null, null, null)));
        assertEquals("https://open.example.com/h?***", NotificationRecordRules.receiverSummary(
                msg(Channel.WEBHOOK, null, null, null, null, null, "https://open.example.com/h?key=k")));
        assertEquals("广播", NotificationRecordRules.receiverSummary(
                msg(Channel.WEBSOCKET, null, null, null, null, null, null)));
        assertEquals("用户:3,4", NotificationRecordRules.receiverSummary(
                msg(Channel.WEBSOCKET, List.of(3L, 4L), null, null, null, null, null)));
        assertEquals("", NotificationRecordRules.receiverSummary(null));
    }

    @Test
    void receiverCountShouldDeriveFromSameSourceAsSummary() {
        assertEquals(2, NotificationRecordRules.receiverCount(
                msg(Channel.SMS, null, null, null, null, List.of("13812348000", "13912349000"), null)));
        assertEquals(1, NotificationRecordRules.receiverCount(
                msg(Channel.EMAIL, null, null, null, List.of("zhou@example.com"), null, null)));
        assertEquals(3, NotificationRecordRules.receiverCount(
                msg(Channel.IN_APP, List.of(1L, 2L, 3L), null, null, null, null, null)));
        assertEquals(0, NotificationRecordRules.receiverCount(
                msg(Channel.WEBSOCKET, null, null, null, null, null, null)), "广播记 0");
        assertEquals(1, NotificationRecordRules.receiverCount(
                msg(Channel.WEBHOOK, null, null, null, null, null, "https://open.example.com/h")));
        assertEquals(0, NotificationRecordRules.receiverCount(null));
    }
}
