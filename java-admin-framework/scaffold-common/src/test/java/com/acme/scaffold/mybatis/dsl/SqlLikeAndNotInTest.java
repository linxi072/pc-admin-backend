package com.acme.scaffold.mybatis.dsl;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlLikeAndNotInTest {

    @Test
    void sqlLikeShouldEscapeWildcardsAndBackslash() {
        // 输入中的反斜杠自身也须转义：a\%_b → %a\\\%\_b%（ESCAPE '\' 下逐字匹配）
        assertEquals("%a\\\\\\%\\_b%", SqlLike.contains("a\\%_b"));
        assertEquals("%user\\_1%", SqlLike.contains("user_1"));
        assertEquals("%%", SqlLike.contains(null));
    }

    @Test
    void containsShouldEmitLikeWithEscapeClause() {
        Field<String> f = DSL.field("username", String.class);
        Condition c = f.contains("a%b");
        assertEquals("username LIKE ? ESCAPE '\\'", c.sql());
        assertEquals(List.of("%a\\%b%"), c.binds());

        Condition ci = f.containsIgnoreCase("a_b");
        assertTrue(ci.sql().contains("lower(?) ESCAPE '\\'"));
        assertEquals(List.of("%a\\_b%"), ci.binds());
    }

    @Test
    void notInEmptyOrNullOnlyShouldBeAlwaysTrue() {
        Field<Long> f = DSL.field("user_id", Long.class);
        assertEquals(Condition.TRUE, f.notIn(List.of()));
        assertEquals(Condition.TRUE, f.notIn((java.util.Collection<?>) null));
        assertEquals(Condition.TRUE, f.notIn(Arrays.asList(null, null)));
    }

    @Test
    void notInShouldIgnoreNullElementsAndKeepBindOrder() {
        Field<Long> f = DSL.field("user_id", Long.class);
        Condition c = f.notIn(Arrays.asList(1L, null, 2L));
        assertEquals("user_id NOT IN (?, ?)", c.sql());
        assertEquals(List.of(1L, 2L), c.binds());
    }
}
