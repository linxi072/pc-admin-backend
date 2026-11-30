package com.acme.scaffold.system.notifymgmt.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 通知中心纯函数规则回归：近期条目数收敛、未读合计与两类条目合并倒序截断。 */
class NotificationCenterRulesTest {

    /** 测试条目：时间键 + 标签（公告/站内信共用同一泛型合并入口）。 */
    private record Item(LocalDateTime occurredAt, String label) {
    }

    @Test
    void clampRecentLimitShouldConvergeInsteadOfRejecting() {
        assertEquals(10, NotificationCenterRules.clampRecentLimit(null), "null 取默认");
        assertEquals(10, NotificationCenterRules.clampRecentLimit(10));
        assertEquals(1, NotificationCenterRules.clampRecentLimit(0), "越界收敛而非报错");
        assertEquals(1, NotificationCenterRules.clampRecentLimit(-5));
        assertEquals(50, NotificationCenterRules.clampRecentLimit(50), "上限恰为 MAX_RECENT");
        assertEquals(50, NotificationCenterRules.clampRecentLimit(51));
        assertEquals(50, NotificationCenterRules.clampRecentLimit(1000));
    }

    @Test
    void totalUnreadShouldSumBothSources() {
        assertEquals(0, NotificationCenterRules.totalUnread(0, 0));
        assertEquals(7, NotificationCenterRules.totalUnread(3, 4));
    }

    @Test
    void mergeAndSortRecentShouldMergeSortDescTruncateAndSinkNulls() {
        LocalDateTime t1 = LocalDateTime.of(2026, 1, 1, 10, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 1, 2, 10, 0);
        LocalDateTime t3 = LocalDateTime.of(2026, 1, 3, 10, 0);
        List<Item> announcements = List.of(new Item(t2, "公告-较新"));
        List<Item> messages = List.of(new Item(t3, "站内信-最新"), new Item(null, "站内信-无时间"),
                new Item(t1, "站内信-最旧"));

        List<Item> out = NotificationCenterRules.mergeAndSortRecent(
                announcements, messages, Item::occurredAt, 3);
        assertEquals(List.of("站内信-最新", "公告-较新", "站内信-最旧"),
                out.stream().map(Item::label).toList(), "按 occurredAt 倒序，截断至 limit");
    }

    @Test
    void mergeAndSortRecentShouldHandleNullAndEmptyInputs() {
        Item only = new Item(LocalDateTime.of(2026, 1, 1, 0, 0), "唯一");
        assertEquals(List.of("唯一"), NotificationCenterRules.mergeAndSortRecent(
                null, List.of(only), Item::occurredAt, 10).stream().map(Item::label).toList());
        assertEquals(List.of(), NotificationCenterRules.mergeAndSortRecent(
                List.of(), List.of(), Item::occurredAt, 10));
        assertEquals(List.of(), NotificationCenterRules.mergeAndSortRecent(
                null, null, Item::occurredAt, 10));
    }

    @Test
    void mergeAndSortRecentShouldTieBreakStablyByOccurrence() {
        // 相同时间戳保持合并后的相对次序（公告在前），排序只按时间键
        LocalDateTime same = LocalDateTime.of(2026, 1, 1, 0, 0);
        List<Item> out = NotificationCenterRules.mergeAndSortRecent(
                List.of(new Item(same, "公告")), List.of(new Item(same, "站内信")),
                Item::occurredAt, 10);
        assertEquals(List.of("公告", "站内信"), out.stream().map(Item::label).toList());
    }
}
