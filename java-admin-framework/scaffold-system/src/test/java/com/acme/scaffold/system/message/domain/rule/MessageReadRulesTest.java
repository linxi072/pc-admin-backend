package com.acme.scaffold.system.message.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 站内信已读回执纯函数规则回归：eager 投递模型下的已读率/未读/催办必要性判定。 */
class MessageReadRulesTest {

    @Test
    void readRateShouldReturnZeroWhenTotalMissing() {
        assertEquals(0.0, MessageReadRules.readRate(5, 0));
        assertEquals(0.0, MessageReadRules.readRate(5, -1));
    }

    @Test
    void readRateShouldKeepOneDecimalAndClampNumerator() {
        assertEquals(25.0, MessageReadRules.readRate(25, 100));
        assertEquals(33.3, MessageReadRules.readRate(1, 3), "保留一位小数");
        assertEquals(100.0, MessageReadRules.readRate(100, 100));
        assertEquals(0.0, MessageReadRules.readRate(-1, 100), "负已读按 0 收敛");
        assertEquals(100.0, MessageReadRules.readRate(150, 100), "超分母按分母收敛");
    }

    @Test
    void unreadCountShouldNeverGoNegative() {
        assertEquals(75, MessageReadRules.unreadCount(25, 100));
        assertEquals(0, MessageReadRules.unreadCount(25, 0), "分母缺失返回 0");
        assertEquals(0, MessageReadRules.unreadCount(150, 100));
        assertEquals(100, MessageReadRules.unreadCount(-1, 100));
    }

    @Test
    void hasUnreadShouldGateUnnecessaryReminding() {
        assertTrue(MessageReadRules.hasUnread(25, 100));
        assertFalse(MessageReadRules.hasUnread(100, 100), "全部已读无需催办，避免空发打扰");
        assertFalse(MessageReadRules.hasUnread(0, 0), "分母缺失不催办");
        assertFalse(MessageReadRules.hasUnread(150, 100), "超分母收敛后无未读");
    }

    @Test
    void remindLimitShouldDelegateToSharedRules() {
        assertEquals(MessageReadRules.DEFAULT_REMIND_LIMIT,
                MessageReadRules.resolveRemindLimit(null), "未显式指定取默认");
        assertEquals(1, MessageReadRules.resolveRemindLimit(-1), "下限收敛为 1");
        assertEquals(MessageReadRules.MAX_REMIND_LIMIT,
                MessageReadRules.resolveRemindLimit(500), "上限来自共享规则");
        assertEquals(MessageReadRules.MAX_REMIND_LIMIT,
                MessageReadRules.resolveRemindLimit(9999), "超限收敛");
    }
}
