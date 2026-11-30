package com.acme.scaffold.common.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** OFFSET 深翻页护栏纯函数回归：归一计算、上限边界与护栏文案（单一事实来源）。 */
class PagingRulesTest {

    @Test
    void offsetOfShouldNormalizePageAndSize() {
        assertEquals(0, PagingRules.offsetOf(1, 20));
        assertEquals(20, PagingRules.offsetOf(2, 20));
        // page < 1 归一为第 1 页
        assertEquals(0, PagingRules.offsetOf(0, 20));
        assertEquals(0, PagingRules.offsetOf(-5, 20));
        // size 钳制到 [1, MAX_PAGE_SIZE]
        assertEquals(0, PagingRules.offsetOf(1, 0));
        assertEquals(100, PagingRules.offsetOf(2, 100));
        assertEquals(100, PagingRules.offsetOf(2, 999));
        assertEquals(1, PagingRules.offsetOf(2, -3), "size 下限钳制为 1");
    }

    @Test
    void offsetOfShouldNotOverflowOnExtremeNegativePage() {
        // int 负溢出防护：page 用 long 参与运算，极小负页码归一为第 1 页而非极大正数
        assertEquals(0, PagingRules.offsetOf(Integer.MIN_VALUE, 10));
    }

    @Test
    void exceedsOffsetShouldBeStrictlyGreaterThanLimit() {
        // 恰为 5000 行：不越限（与前端 shouldUseKeyset 严格大于口径一致）
        assertFalse(PagingRules.exceedsOffset(501, 10));
        assertFalse(PagingRules.exceedsOffset(26, 200), "size 钳制后 25*100=2500");
        assertTrue(PagingRules.exceedsOffset(502, 10));
        assertFalse(PagingRules.exceedsOffset(51, 200), "size 钳制后 50*100=5000 恰在上限内");
        assertTrue(PagingRules.exceedsOffset(52, 200), "钳制后 51*100=5100 越限");
    }

    @Test
    void offsetLimitMessageShouldBeVerbatimTemplate() {
        assertEquals("用户列表分页偏移过大（超过 5000 行），请改用游标分页接口 /api/system/users/page-keyset",
                PagingRules.offsetLimitMessage("用户列表", "/api/system/users/page-keyset"));
        assertEquals("站内信分页偏移过大（超过 5000 行），请改用游标分页接口 /api/message/page-keyset",
                PagingRules.offsetLimitMessage("站内信", "/api/message/page-keyset"));
    }
}
