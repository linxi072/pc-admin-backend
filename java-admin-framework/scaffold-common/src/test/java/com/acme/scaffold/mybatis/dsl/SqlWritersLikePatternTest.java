package com.acme.scaffold.mybatis.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * LIKE 模式构造与 ESCAPE 渲染回归：用户输入中的通配符（% / _）必须转义后拼接模式，
 * 配合 like / likeIgnoreCase 的 ESCAPE '\\' 子句，避免用户输入改变匹配语义
 * （全仓统一口径，供各服务筛选条件共用）。
 */
class SqlWritersLikePatternTest {

    @Test
    void likePatternShouldEscapeWildcardsAndTrim() {
        assertEquals("a\\%b\\_c", SqlWriters.likePattern(" a%b_c "));
        assertEquals("plain", SqlWriters.likePattern("plain"));
        assertNull(SqlWriters.likePattern(null));
    }

    @Test
    void likeShouldRenderEscapeClause() {
        Field<String> f = new Field<>("username", String.class);
        Condition cond = f.like("%a\\%b%", '\\');
        assertEquals("username LIKE ? ESCAPE '\\'", cond.sql());
        assertEquals("%a\\%b%", cond.binds().get(0));
    }

    @Test
    void likeIgnoreCaseShouldRenderEscapeClause() {
        Field<String> f = new Field<>("job_name", String.class);
        Condition cond = f.likeIgnoreCase("%a\\%b\\_c%", '\\');
        assertEquals("lower(job_name) LIKE lower(?) ESCAPE '\\'", cond.sql());
        assertEquals("%a\\%b\\_c%", cond.binds().get(0));
    }

    @Test
    void fullPatternCompositionShouldMatchEstablishedReportSemantics() {
        // 与 ReportService.keywordCondition 的端到端组合口径一致：转义 → 包裹 → ESCAPE
        String pattern = "%" + SqlWriters.likePattern("x_y%z") + "%";
        assertEquals("%x\\_y\\%z%", pattern);
        Condition cond = new Field<>("request_path", String.class).like(pattern, '\\');
        assertTrue(cond.sql().contains("ESCAPE '\\'"));
        assertEquals("%x\\_y\\%z%", cond.binds().get(0));
    }
}
