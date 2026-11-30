package com.acme.scaffold.common.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** 通用文本工具回归：truncate 纯截断语义（四处收敛的单一事实来源）。 */
class TextUtilsTest {

    @Test
    void truncateShouldKeepShortTextUntouched() {
        assertEquals("ab", TextUtils.truncate("ab", 3));
        assertEquals("abc", TextUtils.truncate("abc", 3), "恰等长原样返回");
    }

    @Test
    void truncateShouldCutWithoutEllipsis() {
        assertEquals("abc", TextUtils.truncate("abcdef", 3), "纯截断，不追加省略号");
    }

    @Test
    void truncateShouldNormalizeDegenerateInput() {
        assertNull(TextUtils.truncate(null, 10), "null 原样返回");
        assertEquals("", TextUtils.truncate("abc", 0), "max<=0 视为空串");
        assertEquals("", TextUtils.truncate("abc", -1));
        assertEquals("", TextUtils.truncate("", 10));
    }
}
