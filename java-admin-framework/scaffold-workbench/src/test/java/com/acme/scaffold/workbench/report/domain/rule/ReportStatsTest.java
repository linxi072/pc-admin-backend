package com.acme.scaffold.workbench.report.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.workbench.report.domain.ReportDistributionView;
import com.acme.scaffold.workbench.report.domain.ReportSeriesPointView;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 报表统计纯函数回归：分布换算（分桶标签与 SQL 聚合顺序严格一致——NULL 桶优先，
 * 历史缺陷锁定）、P95 最近秩估算、小时/日期连续序列补零。
 */
class ReportStatsTest {

    @Test
    void distributionLabelsMustStartWithNullBucket() {
        // SQL 侧按「NULL 桶优先」聚合，首元素必须是「无耗时记录」，否则标签整体错位一位
        assertEquals("无耗时记录", ReportStats.DURATION_LABELS[0]);
        assertEquals(6, ReportStats.DURATION_LABELS.length);
        assertEquals("<100ms", ReportStats.DURATION_LABELS[1]);
        assertEquals(">5s", ReportStats.DURATION_LABELS[5]);
    }

    @Test
    void toDistributionShouldComputeRatiosRoundedToOneDecimal() {
        List<ReportDistributionView> out = ReportStats.toDistribution(new long[]{1, 2, 3, 2, 1, 1});

        assertEquals(6, out.size());
        assertEquals("无耗时记录", out.get(0).label());
        assertEquals(1L, out.get(0).count());
        // 1/10 → 10.0、3/10 → 30.0（保留 1 位小数）
        assertEquals(10.0, out.get(0).ratio());
        assertEquals(30.0, out.get(2).ratio());
    }

    @Test
    void toDistributionWithZeroTotalShouldReportAllZeroRatios() {
        List<ReportDistributionView> out = ReportStats.toDistribution(new long[]{0, 0, 0, 0, 0, 0});

        assertEquals(6, out.size());
        for (ReportDistributionView d : out) {
            assertEquals(0.0, d.ratio());
            assertEquals(0L, d.count());
        }
    }

    @Test
    void p95ShouldFollowNearestRankAndIgnoreNulls() {
        // 20 个样本：第 ceil(0.95*20)=19 个最小值（1-based）
        List<Long> samples = new java.util.ArrayList<>();
        for (long i = 1; i <= 20; i++) {
            samples.add(i * 10);
        }
        assertEquals(190L, ReportStats.p95Of(samples));
        // null 样本不参与排名
        List<Long> withNulls = Arrays.asList(null, 50L, 100L, null, 200L);
        assertEquals(200L, ReportStats.p95Of(withNulls));
        // 空样本 / 全 null → 0
        assertEquals(0L, ReportStats.p95Of(List.of()));
        assertEquals(0L, ReportStats.p95Of(Arrays.asList(null, null)));
        assertEquals(0L, ReportStats.p95Of(null));
        // 单样本
        assertEquals(42L, ReportStats.p95Of(List.of(42L)));
    }

    @Test
    void fillHourlyShouldProduce24ZeroFilledBuckets() {
        List<ReportSeriesPointView> out = ReportStats.fillHourly(Map.of(
                0, new long[]{5, 2},
                13, new long[]{7, 3, 1},
                23, new long[]{1, 1, 4}));

        assertEquals(24, out.size());
        assertEquals("00:00", out.get(0).bucket());
        assertEquals(5L, out.get(0).visits());
        assertEquals(2L, out.get(0).activeUsers());
        assertEquals(0L, out.get(0).failed());
        // 第三元素为失败数（缺省 0）
        assertEquals(7L, out.get(13).visits());
        assertEquals(1L, out.get(13).failed());
        assertEquals("23:00", out.get(23).bucket());
        assertEquals(4L, out.get(23).failed());
        // 无数据的整点补零
        assertEquals(0L, out.get(12).visits());
        assertEquals("12:00", out.get(12).bucket());
    }

    @Test
    void fillDailyShouldProduceContinuousInclusiveSeries() {
        LocalDate from = LocalDate.of(2026, 11, 30);
        LocalDate to = LocalDate.of(2026, 12, 2);

        List<ReportSeriesPointView> out = ReportStats.fillDaily(from, to, Map.of(
                LocalDate.of(2026, 12, 1), new long[]{9, 4, 2}));

        // 含首尾共 3 天（跨月连续）
        assertEquals(3, out.size());
        assertEquals("11-30", out.get(0).bucket());
        assertEquals(0L, out.get(0).visits());
        assertEquals("12-01", out.get(1).bucket());
        assertEquals(9L, out.get(1).visits());
        assertEquals(2L, out.get(1).failed());
        assertEquals("12-02", out.get(2).bucket());
        assertTrue(out.get(2).visits() == 0L);
    }
}
