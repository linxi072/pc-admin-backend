package com.acme.scaffold.security.password;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

/** 密码历史复用判定纯函数回归：哈希匹配容错与按时间裁剪口径（设计文档 §5.3：保留最近 5 次）。 */
class PasswordHistoryRulesTest {

    /** 确定性匹配器：hash 形态为 "enc:<明文>"，与存储算法无关的纯逻辑测试。 */
    private static final PasswordEncoder DETERMINISTIC = new PasswordEncoder() {
        @Override
        public String encode(CharSequence rawPassword) {
            return "enc:" + rawPassword;
        }

        @Override
        public boolean matches(CharSequence rawPassword, String encodedPassword) {
            return encodedPassword != null && encodedPassword.equals("enc:" + rawPassword);
        }
    };

    @Test
    void isReusedShouldMatchAnyRecentHash() {
        List<String> hashes = List.of("enc:old1", "enc:current");
        assertTrue(PasswordHistoryRules.isReused("current", hashes, DETERMINISTIC));
        assertTrue(PasswordHistoryRules.isReused("old1", hashes, DETERMINISTIC));
        assertFalse(PasswordHistoryRules.isReused("brand-new", hashes, DETERMINISTIC));
    }

    @Test
    void isReusedShouldBeSafeOnDegenerateInput() {
        assertFalse(PasswordHistoryRules.isReused(null, List.of("enc:x"), DETERMINISTIC));
        assertFalse(PasswordHistoryRules.isReused("x", List.of(), DETERMINISTIC));
        assertFalse(PasswordHistoryRules.isReused("x", null, DETERMINISTIC));
        // 历史哈希列表中的脏数据（null 项）不参与匹配也不抛异常、不误报
        assertTrue(PasswordHistoryRules.isReused("x", java.util.Arrays.asList("enc:x", null), DETERMINISTIC),
                "命中项在 null 之前");
        assertFalse(PasswordHistoryRules.isReused("other", java.util.Arrays.asList("enc:x", null), DETERMINISTIC),
                "null 项不得误报为复用");
    }

    @Test
    void idsToPruneShouldKeepLatestNByCreatedAtDesc() {
        PasswordHistoryRecord keep1 = new PasswordHistoryRecord(1L, LocalDateTime.of(2026, 1, 1, 0, 0));
        PasswordHistoryRecord keep2 = new PasswordHistoryRecord(2L, LocalDateTime.of(2026, 3, 1, 0, 0));
        PasswordHistoryRecord drop1 = new PasswordHistoryRecord(3L, LocalDateTime.of(2025, 6, 1, 0, 0));
        PasswordHistoryRecord drop2 = new PasswordHistoryRecord(4L, LocalDateTime.of(2025, 12, 1, 0, 0));
        // 输入无序，验证排序口径：按 createdAt 降序保留最近 2 条，其余从新到旧返回待删 id
        assertEquals(List.of(4L, 3L),
                PasswordHistoryRules.idsToPrune(List.of(drop2, keep1, drop1, keep2), 2));
    }

    @Test
    void idsToPruneShouldHandleBoundaryAndNullTimestamps() {
        assertEquals(List.of(), PasswordHistoryRules.idsToPrune(null, 5));
        assertEquals(List.of(), PasswordHistoryRules.idsToPrune(List.of(), 5));
        List<PasswordHistoryRecord> five = new ArrayList<>();
        for (long i = 1; i <= 5; i++) {
            five.add(new PasswordHistoryRecord(i, LocalDateTime.of(2026, 1, (int) i, 0, 0)));
        }
        assertEquals(List.of(), PasswordHistoryRules.idsToPrune(five, 5), "恰等于上限不裁剪");
        // createdAt 为 null 的记录视为最旧（nullsLast），优先裁剪
        List<PasswordHistoryRecord> withNull = List.of(
                new PasswordHistoryRecord(10L, LocalDateTime.of(2026, 5, 1, 0, 0)),
                new PasswordHistoryRecord(11L, null));
        assertEquals(List.of(11L), PasswordHistoryRules.idsToPrune(withNull, 1));
    }
}
