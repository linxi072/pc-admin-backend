package com.acme.scaffold.system.announcement.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 公告已读回执纯函数规则回归：已读率/未读推导（懒插入模型分母口径）与催办判定。 */
class AnnouncementReadRulesTest {

    @Test
    void readRateShouldReturnZeroWhenAudienceMissing() {
        assertEquals(0.0, AnnouncementReadRules.readRate(5, 0), "分母缺失不造分母，避免假精确");
        assertEquals(0.0, AnnouncementReadRules.readRate(5, -1));
        assertEquals(0.0, AnnouncementReadRules.readRate(0, 0));
    }

    @Test
    void readRateShouldKeepOneDecimalAndClampNumerator() {
        assertEquals(33.3, AnnouncementReadRules.readRate(1, 3), "保留一位小数");
        assertEquals(66.7, AnnouncementReadRules.readRate(2, 3));
        assertEquals(100.0, AnnouncementReadRules.readRate(3, 3));
        assertEquals(0.0, AnnouncementReadRules.readRate(-5, 3), "负已读按 0 收敛");
        assertEquals(100.0, AnnouncementReadRules.readRate(9, 3), "超出分母按分母收敛");
    }

    @Test
    void unreadCountShouldDeriveFromSameDenominator() {
        assertEquals(2, AnnouncementReadRules.unreadCount(1, 3));
        assertEquals(0, AnnouncementReadRules.unreadCount(1, 0), "分母缺失返回 0，前端按暂无数据展示");
        assertEquals(3, AnnouncementReadRules.unreadCount(-1, 3), "负已读按 0 收敛");
        assertEquals(0, AnnouncementReadRules.unreadCount(9, 3), "超分母收敛不为负");
    }

    @Test
    void remindLimitShouldDelegateToSharedRules() {
        assertEquals(AnnouncementReadRules.DEFAULT_REMIND_LIMIT,
                AnnouncementReadRules.resolveRemindLimit(null));
        assertEquals(1, AnnouncementReadRules.resolveRemindLimit(0));
        assertEquals(AnnouncementReadRules.MAX_REMIND_LIMIT,
                AnnouncementReadRules.resolveRemindLimit(9999));
    }

    @Test
    void onlyPublishedAnnouncementsShouldBeRemindable() {
        assertTrue(AnnouncementReadRules.isRemindable("PUBLISHED"));
        assertFalse(AnnouncementReadRules.isRemindable("DRAFT"));
        assertFalse(AnnouncementReadRules.isRemindable("OFFLINE"));
        assertFalse(AnnouncementReadRules.isRemindable("EXPIRED"));
        assertFalse(AnnouncementReadRules.isRemindable(null));
    }
}
