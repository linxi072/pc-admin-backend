package com.acme.scaffold.system.notifydigest.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 通知聚合摘要规则回归：配置匹配、单行摘要、条目保留与摘要正文渲染。 */
class NotificationDigestRulesTest {

    // ------------------------------------------------------------------
    // 配置匹配
    // ------------------------------------------------------------------

    @Test
    void matchesConfiguredShouldBeCaseInsensitiveWithBlankFallback() {
        assertTrue(NotificationDigestRules.matchesConfigured("notice", List.of("NOTICE")));
        assertTrue(NotificationDigestRules.matchesConfigured(" NOTICE ", List.of("notice")));
        assertTrue(NotificationDigestRules.matchesConfigured(null, List.of("NOTICE")),
                "空白 msgType 按缺省 NOTICE 归一");
        assertFalse(NotificationDigestRules.matchesConfigured("ALERT", List.of("NOTICE")));
        assertFalse(NotificationDigestRules.matchesConfigured("ALERT", null));
        assertFalse(NotificationDigestRules.matchesConfigured("ALERT", List.of()));
        assertFalse(NotificationDigestRules.matchesConfigured("NOTICE", List.of("  ", "")),
                "空白候选元素忽略");
    }

    @Test
    void normalizeMsgTypeShouldUpperCaseAndFallbackToNotice() {
        assertEquals("NOTICE", NotificationDigestRules.normalizeMsgType(" notice "));
        assertEquals("ALERT", NotificationDigestRules.normalizeMsgType("Alert"));
        assertEquals("NOTICE", NotificationDigestRules.normalizeMsgType(null));
        assertEquals("NOTICE", NotificationDigestRules.normalizeMsgType("  "));
    }

    // ------------------------------------------------------------------
    // 条目摘要与保留
    // ------------------------------------------------------------------

    @Test
    void summarizeItemShouldPreferTitleFoldSpaceAndCap() {
        assertEquals("发布通知", NotificationDigestRules.summarizeItem(" 发布通知 ", "正文"));
        assertEquals("正文", NotificationDigestRules.summarizeItem("  ", "正文"),
                "标题空白回退正文");
        assertEquals("正文", NotificationDigestRules.summarizeItem(null, "正文"));
        assertEquals("", NotificationDigestRules.summarizeItem(null, "   "), "全空白返回空串");
        assertEquals("a b c", NotificationDigestRules.summarizeItem("a\r\nb\t c", null),
                "空白折叠为单空格");
        String longTitle = "x".repeat(120);
        assertEquals("x".repeat(80), NotificationDigestRules.summarizeItem(longTitle, null),
                "截断至 80 且不追加省略号（条目紧凑排列）");
    }

    @Test
    void appendItemShouldKeepLatestMaxItemsAndNotMutateInput() {
        List<String> current = List.of("1", "2", "3");
        List<String> out = NotificationDigestRules.appendItem(current, "4", 3);
        assertEquals(List.of("2", "3", "4"), out, "超出丢弃最旧");
        assertEquals(List.of("1", "2", "3"), current, "入参不被改动");
        assertEquals(List.of("new"), NotificationDigestRules.appendItem(null, "new", 3));
        assertEquals(List.of("latest"),
                NotificationDigestRules.appendItem(List.of("old1", "old2"), "latest", 0),
                "maxItems<=0 按 1 处理，至少保留最新一条");
    }

    // ------------------------------------------------------------------
    // 摘要正文渲染
    // ------------------------------------------------------------------

    @Test
    void renderItemsShouldNumberLinesAndCompensateTotalCount() {
        assertEquals("", NotificationDigestRules.renderItems(List.of(), 0));
        assertEquals("", NotificationDigestRules.renderItems(null, 5));
        assertEquals("1. a\n2. b", NotificationDigestRules.renderItems(List.of("a", "b"), 2),
                "全量条数未超出保留条数时省略后缀");
        assertEquals("1. a\n2. b\n…共5条",
                NotificationDigestRules.renderItems(List.of("a", "b"), 5),
                "全量条数由 itemCount 补偿表达");
    }
}
