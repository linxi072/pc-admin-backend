package com.acme.scaffold.monitor.alert.rules;

import com.acme.scaffold.monitor.alert.AlertInboxEntry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 告警收件箱筛选与汇总的 severity 口径一致性回归。 */
class AlertInboxRulesTest {

    @Test
    void filterAndSummarizeShareBoundedNormalizedSeverityKey() {
        String longSeverity = "P1-VERY-HIGH-PRIORITY-ALERT-SEVERITY-LABEL-EXCEEDING-THIRTY-TWO-CHARS";
        String prefix = longSeverity.substring(0, AlertInboxRules.MAX_SEVERITY_LEN)
                .toLowerCase(java.util.Locale.ROOT);
        AlertInboxEntry longEntry = entry("1", "  " + longSeverity + "  ", "firing");
        AlertInboxEntry unknownEntry = entry("2", null, "resolved");
        List<AlertInboxEntry> entries = List.of(longEntry, unknownEntry);

        Map<String, Integer> counts = AlertInboxRules.summarize(entries, 200).severityCounts();
        assertEquals(2, counts.size());
        assertEquals(1, counts.get(prefix), "汇总键应与筛选键同口径并按 32 字符截断");
        assertEquals(1, counts.get(AlertInboxRules.UNKNOWN_SEVERITY));
        assertEquals(entries.size(), counts.values().stream().mapToInt(Integer::intValue).sum());

        assertEquals(1, AlertInboxRules.filter(entries, null, prefix).size(),
                "按截断后的 severity 查询应命中超长标签条目");
        assertEquals(1, AlertInboxRules.filter(entries, null, AlertInboxRules.UNKNOWN_SEVERITY).size(),
                "按 unknown 查询应命中缺失 severity 条目");
    }

    private static AlertInboxEntry entry(String id, String severity, String status) {
        return new AlertInboxEntry(id, Instant.parse("2026-12-29T00:00:00Z"), status,
                "alert-" + id, severity, "summary", "instance-1", null, null);
    }
}
