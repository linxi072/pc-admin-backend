package com.acme.scaffold.system.dashboard.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.observability.ObservabilitySnapshot;
import com.acme.scaffold.system.dashboard.domain.model.TrendPoint;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 运营总览纯函数规则回归：非负钳制、总览快照组装与稀疏趋势点补齐（M27）。 */
class DashboardRulesTest {

    @Test
    void clampNonNegativeShouldSinkNegatives() {
        assertEquals(0, DashboardRules.clampNonNegative(-5));
        assertEquals(0, DashboardRules.clampNonNegative(0));
        assertEquals(7, DashboardRules.clampNonNegative(7));
    }

    @Test
    void clampDaysShouldConvergeTo1Until90() {
        assertEquals(1, DashboardRules.clampDays(0), "越界收敛而非报错");
        assertEquals(1, DashboardRules.clampDays(-3));
        assertEquals(1, DashboardRules.clampDays(1));
        assertEquals(90, DashboardRules.clampDays(90), "上界恰为 MAX_TREND_DAYS");
        assertEquals(90, DashboardRules.clampDays(365), "超长区间钳制防拖垮统计查询");
    }

    @Test
    void buildOverviewShouldClampCountsAndFallbackTimestamp() {
        var view = DashboardRules.buildOverview(
                -1, 10, -2, 20, -3, 30, -4, 40, 1_700_000_000_000L);
        assertEquals(0, view.tenantCount(), "负计数钳制为 0，展示层绝不出现负值");
        assertEquals(10, view.userCount());
        assertEquals(40, view.loginLogTodayCount());
        assertEquals(1_700_000_000_000L, view.generatedAt());
        assertEquals(0, view.nPlusOneSuspectTotal(), "未传可观测快照时回落 EMPTY");
        assertFalse(view.traceRecorderEnabled(), "EMPTY 快照记录器未开启");
    }

    @Test
    void buildOverviewShouldClampObservabilitySnapshot() {
        ObservabilitySnapshot dirty = new ObservabilitySnapshot(
                -1, 5, -2, true, -3, 10, 20);
        var view = DashboardRules.buildOverview(
                1, 2, 3, 4, 5, 6, 7, 8, dirty, 1_700_000_000_000L);
        assertEquals(0, view.nPlusOneSuspectTotal(), "快照负值经 clampNonNegative 归零");
        assertEquals(5, view.nPlusOneSuspectRetained());
        assertEquals(0, view.lastBreachAtMillis());
        assertTrue(view.traceRecorderEnabled());
        assertEquals(0, view.traceRetained());
        assertEquals(10, view.traceTotal());
        assertEquals(20, view.traceErrorTotal());
    }

    @Test
    void fillDailyGapsShouldFillMissingDaysAndDedup() {
        LocalDate today = LocalDate.of(2026, 1, 10);
        List<TrendPoint> sparse = java.util.Arrays.asList(
                new TrendPoint(LocalDate.of(2026, 1, 9), 5L),
                new TrendPoint(LocalDate.of(2026, 1, 9), 9L),
                new TrendPoint(LocalDate.of(2026, 1, 10), -3L),
                null,
                new TrendPoint(null, 7L));
        List<TrendPoint> out = DashboardRules.fillDailyGaps(sparse, 3, today);
        assertEquals(3, out.size(), "从 today-(days-1) 到 today 连续补齐");
        assertEquals(0L, out.get(0).value(), "01-08 缺失日计 0");
        assertEquals(5L, out.get(1).value(), "重复日期取首个");
        assertEquals(0L, out.get(2).value(), "负值经非负钳制");
    }

    @Test
    void buildTrendShouldNormalizeDaysAndFillSixSequences() {
        LocalDate today = LocalDate.of(2026, 1, 10);
        var trend = DashboardRules.buildTrend(
                List.of(new TrendPoint(today, 3L)), null, null, null, null, null,
                2, today, 1_700_000_000_000L);
        assertEquals(2, trend.days(), "days 经钳制回传");
        assertEquals(2, trend.newUsers().size());
        assertEquals(3L, trend.newUsers().get(1).value());
        assertEquals(2, trend.newTenants().size(), "null 序列按全零补齐");
        assertEquals(0L, trend.newTenants().get(0).value());
        assertEquals(1_700_000_000_000L, trend.generatedAt());
    }

    @Test
    void metricOrderShouldBeStable() {
        List<String> order = DashboardRules.metricOrder();
        assertEquals(15, order.size());
        assertEquals("tenantCount", order.get(0));
        assertEquals("traceErrorTotal", order.get(14));
    }
}
