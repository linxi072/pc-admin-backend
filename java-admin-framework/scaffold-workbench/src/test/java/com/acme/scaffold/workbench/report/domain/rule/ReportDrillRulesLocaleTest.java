package com.acme.scaffold.workbench.report.domain.rule;

import com.acme.scaffold.workbench.report.dto.ReportRange;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Locale;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 报表下钻日期解析须与 Locale.ROOT 产出的时间桶/日期口径保持一致。 */
class ReportDrillRulesLocaleTest {

    @Test
    void resolveDayShouldParseAsciiBucketsUnderLocaleSensitiveDefault() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("ar", "EG"));
            ReportRange.ResolvedWindow window = new ReportRange.ResolvedWindow(
                    LocalDateTime.of(2026, 12, 20, 0, 0),
                    LocalDateTime.of(2026, 12, 31, 23, 59, 59),
                    ReportRange.BucketMode.DAY);
            assertEquals(LocalDate.of(2026, 12, 28), ReportDrillRules.resolveDay("12-28", window));
            assertEquals(LocalDate.of(2026, 12, 25), ReportDrillRules.resolveDay("2026-12-25", window));
        } finally {
            Locale.setDefault(original);
        }
    }
}
