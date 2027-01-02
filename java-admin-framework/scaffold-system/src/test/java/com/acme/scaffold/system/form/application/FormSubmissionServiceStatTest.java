package com.acme.scaffold.system.form.application;

import com.acme.scaffold.mybatis.dsl.Record2;
import com.acme.scaffold.system.form.dto.FormSubmissionFormCount;
import com.acme.scaffold.system.form.dto.FormSubmissionStat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 表单提交统计由 SQL 分组下推后，总数与按表单聚合口径的回归。 */
class FormSubmissionServiceStatTest {

    @Test
    void buildStatSumsGroupedCountsAndResolvesNames() {
        Map<String, String> names = Map.of("feedback", "反馈表", "leave", "请假表");
        List<Record2<String, Integer>> rows = List.of(
                row("feedback", 12L),
                row("leave", 5L),
                row("unknown", 3L));

        FormSubmissionStat stat = FormSubmissionService.buildStat(rows, names);

        assertEquals(20L, stat.totalCount());
        assertEquals(3, stat.byForm().size());
        assertEquals(new FormSubmissionFormCount("feedback", "反馈表", 12L), stat.byForm().get(0));
        assertEquals(new FormSubmissionFormCount("leave", "请假表", 5L), stat.byForm().get(1));
        assertEquals(new FormSubmissionFormCount("unknown", "unknown", 3L), stat.byForm().get(2));
    }

    @Test
    void buildStatHandlesEmptyAndDuplicateCodes() {
        assertEquals(0L, FormSubmissionService.buildStat(List.of(), Map.of()).totalCount());
        FormSubmissionStat stat = FormSubmissionService.buildStat(
                List.of(row("a", 2L), row("a", 3L)), Map.of());
        assertEquals(5L, stat.totalCount());
        assertEquals(1, stat.byForm().size());
        assertEquals(5L, stat.byForm().get(0).count());
        assertTrue(stat.byForm().get(0).formName().equals("a"));
    }

    private static Record2<String, Integer> row(String code, Object count) {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("form_code", code);
        raw.put("cnt", count);
        return new Record2<>(raw, List.of("form_code", "cnt"),
                new Class<?>[]{String.class, Integer.class});
    }
}
