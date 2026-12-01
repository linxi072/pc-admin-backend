package com.acme.scaffold.workbench.report.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.export.XlsxSheet;
import com.acme.scaffold.workbench.report.domain.ReportCategoryStatView;
import com.acme.scaffold.workbench.report.domain.ReportDetailTableView;
import com.acme.scaffold.workbench.report.domain.ReportDistributionView;
import com.acme.scaffold.workbench.report.domain.ReportQuery;
import com.acme.scaffold.workbench.report.domain.ReportRange;
import com.acme.scaffold.workbench.report.domain.ReportSeriesPointView;
import com.acme.scaffold.workbench.report.domain.ReportStatusStatView;
import com.acme.scaffold.workbench.report.domain.ReportSummaryView;
import com.acme.scaffold.workbench.report.domain.ReportType;
import com.acme.scaffold.workbench.report.domain.ReportView;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 报表导出行模型纯函数回归：CSV 多段结构（标题段 / 汇总 / 分布 / 明细 / 趋势）、
 * 使用视角与统计视角的标签口径、明细缺失 key 归一空串、文件名与 BOM/CRLF 字节、
 * 多 Sheet 模型与 CSV 同源同口径（汇总页统计视角差异行、明细页缺失 key 归一）。
 */
class ReportCsvWriterSheetsTest {

    private static ReportQuery query(ReportType type, String keyword) {
        return new ReportQuery(type, ReportRange.LAST_7D, LocalDate.of(2026, 11, 25),
                LocalDate.of(2026, 12, 1), null, null, keyword, null, null);
    }

    private static ReportSummaryView summary() {
        return new ReportSummaryView(120, 30, 95.0, 5, 80, 6, 900, 450);
    }

    private static ReportView usageView() {
        return new ReportView(ReportType.USAGE.name(), "使用统计", "LAST_7D",
                "2026-11-25 00:00:00", "2026-12-01 23:59:59", summary(),
                List.of(new ReportSeriesPointView("11-30", 10, 3, 1)),
                List.of(new ReportCategoryStatView("system", 60, 50.0)),
                List.of(new ReportStatusStatView("成功", 114, 95.0)),
                List.of(), null);
    }

    private static ReportView jobExecView(ReportDetailTableView details) {
        return new ReportView(ReportType.JOB_EXEC.name(), "定时任务执行统计", "LAST_7D",
                "2026-11-25 00:00:00", "2026-12-01 23:59:59", summary(),
                List.of(new ReportSeriesPointView("12-01", 40, 9, 2)),
                List.of(), List.of(),
                List.of(new ReportDistributionView("无耗时记录", 6, 5.0)),
                details);
    }

    // ------------------------------------------------------------------
    // ReportCsvWriter
    // ------------------------------------------------------------------

    @Test
    void linesShouldContainHeaderSegmentAndKeywordOnlyWhenPresent() {
        List<List<String>> lines = ReportCsvWriter.lines(query(ReportType.USAGE, " 订单 "),
                usageView());

        assertEquals(List.of("报表管理导出", "", ""), lines.get(0));
        assertEquals(List.of("统计窗口", "2026-11-25 00:00:00 ~ 2026-12-01 23:59:59"), lines.get(1));
        assertEquals(List.of("报表类型", "使用统计"), lines.get(2));
        // 关键字去空白后透出
        assertEquals(List.of("关键字", "订单"), lines.get(3));
    }

    @Test
    void linesWithoutKeywordShouldOmitKeywordRow() {
        List<List<String>> lines = ReportCsvWriter.lines(query(ReportType.USAGE, null), usageView());

        // 标题段仅 3 行（无关键字行），段间以空行分隔
        assertFalse(lines.stream().anyMatch(l -> !l.isEmpty() && "关键字".equals(l.get(0))));
        assertEquals(List.of("统计窗口", "2026-11-25 00:00:00 ~ 2026-12-01 23:59:59"), lines.get(1));
    }

    @Test
    void usageViewShouldEmitCategoryStatusAndTrendSegments() {
        List<List<String>> lines = ReportCsvWriter.lines(query(ReportType.USAGE, null), usageView());

        assertTrue(lines.contains(List.of("汇总指标", "数值", "")));
        assertTrue(lines.contains(List.of("访问量", "120", "")));
        assertTrue(lines.contains(List.of("涉及模块数", "5", "")));
        assertTrue(lines.contains(List.of("类别分布", "操作次数", "占比(%)")));
        assertTrue(lines.contains(List.of("system", "60", "50.0")));
        assertTrue(lines.contains(List.of("状态分布", "操作次数", "占比(%)")));
        assertTrue(lines.contains(List.of("成功", "114", "95.0")));
        assertTrue(lines.contains(List.of("时间", "访问量", "活跃用户数", "失败数")));
        assertTrue(lines.contains(List.of("11-30", "10", "3", "1")));
    }

    @Test
    void statViewShouldUseTypeSpecificLabelsAndDetailNormalization() {
        ReportDetailTableView details = new ReportDetailTableView(
                List.of(new ReportDetailTableView.Column("jobName", "任务名"),
                        new ReportDetailTableView.Column("duration", "耗时")),
                List.of(Map.of("jobName", "演示任务"),
                        Map.of("duration", "120")));
        List<List<String>> lines = ReportCsvWriter.lines(query(ReportType.JOB_EXEC, null),
                jobExecView(details));

        // 统计视角主/次指标标签按类型切换
        assertTrue(lines.contains(List.of("执行次数", "120", "")));
        assertTrue(lines.contains(List.of("涉及任务数", "30", "")));
        assertTrue(lines.contains(List.of("分布", "数量", "占比(%)")));
        assertTrue(lines.contains(List.of("无耗时记录", "6", "5.0")));
        assertTrue(lines.contains(List.of("明细")));
        assertTrue(lines.contains(List.of("任务名", "耗时")));
        // 行数据缺 key 归一空串（null → ""，与迁移前 escapeCsv 一致）
        assertTrue(lines.contains(List.of("演示任务", "")));
        assertTrue(lines.contains(List.of("", "120")));
        assertTrue(lines.contains(List.of("时间", "执行次数", "涉及任务数", "失败数")));
    }

    @Test
    void fileNameShouldFollowRangeAndDateConvention() {
        String name = ReportCsvWriter.fileName(query(ReportType.JOB_EXEC, null), jobExecView(null));
        assertEquals("报表管理_LAST_7D_2026-11-25_2026-12-01.csv", name);
    }

    @Test
    void csvBytesShouldStartWithBomAndUseCrlf() {
        byte[] bytes = ReportCsvWriter.toCsvBytes(List.of(
                List.of("指标", "数值"), List.of("访问量", "120")));

        String text = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(text.startsWith("﻿"), "UTF-8 BOM 保证 Excel 中文不乱码");
        assertTrue(text.contains("指标,数值"));
        assertTrue(text.contains("访问量,120"));
        assertTrue(text.contains("\r\n"), "行尾统一 CRLF");
    }

    @Test
    void statViewClassificationAndLabelMapping() {
        assertTrue(ReportCsvWriter.isStatView("JOB_EXEC"));
        assertTrue(ReportCsvWriter.isStatView("LOGIN"));
        assertTrue(ReportCsvWriter.isStatView("API_CALL"));
        assertFalse(ReportCsvWriter.isStatView("USAGE"));
        assertFalse(ReportCsvWriter.isStatView("CATEGORY"));
        assertEquals("执行次数", ReportCsvWriter.mainLabel("JOB_EXEC"));
        assertEquals("登录次数", ReportCsvWriter.mainLabel("LOGIN"));
        assertEquals("调用量", ReportCsvWriter.mainLabel("API_CALL"));
        assertEquals("涉及任务数", ReportCsvWriter.secondaryLabel("JOB_EXEC"));
        assertEquals("活跃登录用户", ReportCsvWriter.secondaryLabel("LOGIN"));
        assertEquals("涉及端点数", ReportCsvWriter.secondaryLabel("API_CALL"));
    }

    // ------------------------------------------------------------------
    // ReportSheets（与 CSV 同源同口径）
    // ------------------------------------------------------------------

    @Test
    void usageSheetsShouldContainCategoryAndStatusPages() {
        List<XlsxSheet> sheets = ReportSheets.sheets(query(ReportType.USAGE, null), usageView());

        assertEquals(4, sheets.size());
        assertEquals("汇总", sheets.get(0).name());
        assertEquals(List.of("指标", "数值"), sheets.get(0).headers());
        // 使用视角汇总含「涉及模块数」行
        assertTrue(sheets.get(0).rows().contains(List.of("涉及模块数", "5")));
        assertEquals("类别分布", sheets.get(1).name());
        assertTrue(sheets.get(1).rows().contains(List.of("system", "60", "50.0")));
        assertEquals("状态分布", sheets.get(2).name());
        // 趋势页表头为使用视角口径
        assertEquals(List.of("时间", "访问量", "活跃用户数", "失败数"), sheets.get(3).headers());
        assertTrue(sheets.get(3).rows().contains(List.of("11-30", "10", "3", "1")));
    }

    @Test
    void statSheetsShouldContainDistributionDetailAndTypedTrendHeaders() {
        ReportDetailTableView details = new ReportDetailTableView(
                List.of(new ReportDetailTableView.Column("jobName", "任务名")),
                List.of(Map.of("jobName", "演示任务")));
        List<XlsxSheet> sheets = ReportSheets.sheets(query(ReportType.JOB_EXEC, null),
                jobExecView(details));

        assertEquals(4, sheets.size());
        // 统计视角汇总：主/次指标两行打头，无「涉及模块数」行
        assertTrue(sheets.get(0).rows().contains(List.of("执行次数", "120")));
        assertTrue(sheets.get(0).rows().contains(List.of("涉及任务数", "30")));
        assertFalse(sheets.get(0).rows().stream().anyMatch(r -> "涉及模块数".equals(r.get(0))));
        assertEquals("分布", sheets.get(1).name());
        assertEquals("明细", sheets.get(2).name());
        assertEquals(List.of("任务名"), sheets.get(2).headers());
        assertEquals(List.of("演示任务"), sheets.get(2).rows().get(0));
        // 趋势页表头按类型切换主/次指标
        assertEquals(List.of("时间", "执行次数", "涉及任务数", "失败数"), sheets.get(3).headers());
    }

    @Test
    void statSheetsWithoutDetailColumnsShouldSkipDetailPage() {
        List<XlsxSheet> sheets = ReportSheets.sheets(query(ReportType.JOB_EXEC, null),
                jobExecView(null));

        assertEquals(3, sheets.size());
        assertEquals("汇总", sheets.get(0).name());
        assertEquals("分布", sheets.get(1).name());
        assertEquals("趋势", sheets.get(2).name());
    }
}
