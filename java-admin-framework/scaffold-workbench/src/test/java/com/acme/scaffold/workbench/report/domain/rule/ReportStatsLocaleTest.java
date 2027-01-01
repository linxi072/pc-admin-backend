package com.acme.scaffold.workbench.report.domain.rule;

import com.acme.scaffold.workbench.report.dto.ReportSeriesPointVO;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 报表时间桶标签在区域敏感默认 Locale 下仍输出 ASCII 数字口径的回归。 */
class ReportStatsLocaleTest {

    @Test
    void timeBucketsShouldStayAsciiUnderLocaleSensitiveDefault() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("ar", "EG"));
            List<ReportSeriesPointVO> hourly = ReportStats.fillHourly(Map.of(9, new long[]{3L, 2L}));
            assertEquals(24, hourly.size());
            assertEquals("00:00", hourly.get(0).bucket());
            assertEquals("09:00", hourly.get(9).bucket());

            List<ReportSeriesPointVO> daily = ReportStats.fillDaily(
                    LocalDate.of(2026, 12, 28), LocalDate.of(2026, 12, 29), Map.of());
            assertEquals("12-28", daily.get(0).bucket());
            assertEquals("12-29", daily.get(1).bucket());
        } finally {
            Locale.setDefault(original);
        }
    }
}
