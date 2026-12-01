package com.acme.scaffold.workbench.report.service;

import com.acme.scaffold.common.constant.CommonConstants;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.Field;
import com.acme.scaffold.mybatis.dsl.Record2;
import com.acme.scaffold.mybatis.dsl.Record3;
import com.acme.scaffold.mybatis.dsl.Record4;
import com.acme.scaffold.mybatis.dsl.Result;
import com.acme.scaffold.mybatis.dsl.SqlTables.TableRef;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.workbench.report.domain.rule.ReportCsvWriter;
import com.acme.scaffold.workbench.report.domain.rule.ReportDrillRules;
import com.acme.scaffold.workbench.report.domain.rule.ReportStats;
import com.acme.scaffold.workbench.report.domain.DrillDimension;
import com.acme.scaffold.workbench.report.domain.DrillResultView;
import com.acme.scaffold.workbench.report.domain.ReportCategoryStatView;
import com.acme.scaffold.workbench.report.domain.ReportCsvView;
import com.acme.scaffold.workbench.report.domain.ReportDetailTableView;
import com.acme.scaffold.workbench.report.domain.ReportDistributionView;
import com.acme.scaffold.workbench.report.domain.ReportQuery;
import com.acme.scaffold.workbench.report.domain.ReportRange;
import com.acme.scaffold.workbench.report.domain.ReportSeriesPointView;
import com.acme.scaffold.workbench.report.domain.ReportStatusStatView;
import com.acme.scaffold.workbench.report.domain.ReportSummaryView;
import com.acme.scaffold.workbench.report.domain.ReportType;
import com.acme.scaffold.workbench.report.domain.ReportView;
import com.acme.scaffold.workbench.report.domain.SortField;
import com.acme.scaffold.workbench.report.domain.SortOrder;
import java.math.BigDecimal;
import java.time.LocalDate;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 报表管理聚合：不引入独立统计表，直接对业务日志做聚合查询。
 *
 * <p>数据源与报表类型映射：
 * <ul>
 *   <li>{@link ReportType#USAGE} / {@link #CATEGORY} / {@link #STATUS}：{@code sys_operation_log}（审计日志）——
 *       已覆盖「谁、在何时、对哪个模块、做了什么、成功与否」，足以支撑访问量 / 使用频次 / 活跃用户 / 成败分布；</li>
 *   <li>{@link ReportType#JOB_EXEC}：{@code sys_job_log}——执行成功率 / 失败率 / 耗时分布 / 最近执行明细；</li>
 *   <li>{@link ReportType#LOGIN}：{@code sys_login_log}——登录次数 / 活跃用户趋势 / 异常登录记录；</li>
 *   <li>{@link ReportType#API_CALL}：{@code sys_operation_log}——调用量 / 响应时间 / 错误率。</li>
 * </ul>
 *
 * <p>设计要点：
 * <ul>
 *   <li><b>连续序列补零</b>：趋势按天/小时分桶后，对窗口内所有桶位（含无数据的桶）统一补零，
 *       前端可直接渲染折线/面积图，无需二次补点；</li>
 *   <li><b>关键字筛选</b>：JOB_EXEC→任务名、LOGIN→用户名、API_CALL→请求路径，含 SQL 通配符转义；</li>
 *   <li><b>纯函数可测</b>：时间窗解析见 {@link ReportRange}；统计纯函数（连续补零 {@code fillHourly/fillDaily}、
 *       分布换算 {@code toDistribution}、P95 {@code p95Of}）已抽离至 {@link ReportStats}，便于离线单测；
 *       关键字条件见 {@link #keywordCondition}；</li>
 *   <li><b>P95 策略</b>：样本量 ≤ {@value #P95_MEMORY_LIMIT} 时内存精确计算（最近秩法），
 *       超过则退化为最大值，避免大窗口全量排序拖垮数据库；</li>
 *   <li><b>租户口径</b>：聚合条件统一经 {@link SqlWriters#withTenant} 按当前租户作用域施加
 *       （与日志写入时的租户归属同源），不硬编码 tenant_id——强隔离开启时租户内聚合、
 *       隔离关闭时保持既有单租户行为。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class ReportService {
    private static final SqlTables.TableRef SYS_JOB_LOG = SqlTables.SYS_JOB_LOG;
    private static final SqlTables.TableRef SYS_LOGIN_LOG = SqlTables.SYS_LOGIN_LOG;
    private static final SqlTables.TableRef SYS_OPERATION_LOG = SqlTables.SYS_OPERATION_LOG;

    private final DSLContext dsl;

    /** 趋势序列空桶占位转由 {@link ReportStats} 承载（见 {@code ReportStats#ZERO}）。 */
    private static final DateTimeFormatter WINDOW_FMT = DateTimeFormatter.ofPattern(CommonConstants.DATE_TIME_PATTERN);
    private static final DateTimeFormatter DETAIL_TIME_FMT = DateTimeFormatter.ofPattern(CommonConstants.DATE_TIME_PATTERN);

    /** 明细表默认行数上限（最近执行 / 异常登录 / Top 接口）。 */
    private static final int DETAIL_LIMIT = 10;
    /** P95 内存精确计算的最大样本量（超过则退化为 max，避免大窗口全量排序）。 */
    private static final int P95_MEMORY_LIMIT = 5000;
    /**
     * 耗时分布分桶标签（与持久层 {@code durationCounts} SQL 聚合顺序严格一致）已迁移至
     * {@link ReportStats#DURATION_LABELS}，本类不再持有常量。
     */
    /** 定时任务日志状态：成功。 */
    private static final String JOB_STATUS_SUCCESS = "SUCCESS";
    /** 定时任务日志状态：失败。 */
    private static final String JOB_STATUS_FAILED = "FAILED";
    /** 登录日志结果：成功 / 失败。 */
    private static final String LOGIN_RESULT_SUCCESS = "SUCCESS";
    private static final String LOGIN_RESULT_FAILURE = "FAILURE";
    /** 登录方式中文标签（其余取值原样展示）。 */
    private static final String LOGIN_TYPE_PASSWORD_LABEL = "密码登录";

    // ==================================================================
    // 入口：按报表类型路由
    // ==================================================================

    /** 生成完整报表（汇总 / 趋势 / 分布 / 明细，按类型组装）。 */
    public ReportView report(ReportQuery query) {
        ReportRange.ResolvedWindow w =
                query.rangeType().resolve(LocalDateTime.now(), query.start(), query.end());
        return switch (query.type()) {
            case USAGE, CATEGORY, STATUS -> buildUsageView(query, w);
            case JOB_EXEC -> buildJobExecView(query, w);
            case LOGIN -> buildLoginView(query, w);
            case API_CALL -> buildApiCallView(query, w);
        };
    }

    // ==================================================================
    // 下钻（点击维度钻取更细粒度数据）：在既有聚合条件上叠加父级过滤
    // ==================================================================

    /**
     * 报表下钻：在 {@link #report} 既有查询条件（类型 / 时间范围 / 类别 / 状态 / 关键字）之上，
     * 叠加一个父级维度过滤后返回更细粒度时间序列（或明细表）。
     *
     * <p>设计要点（最少侵入）：
     * <ul>
     *   <li><b>复用既有聚合</b>：底层的 {@code baseCondition}/{@code statCondition}/{@code keywordCondition}
     *       以及 {@code buildTrend}/{@code buildStatTrend} 一律复用，下钻仅追加一个等值/范围谓词；</li>
     *   <li><b>时间序列不变形</b>：非时间维度下钻返回与主报表同窗口、同粒度的序列（已按父级过滤）；
     *       {@link DrillDimension#TIME_DAY} 则将窗口收敛到单日并切换到逐小时粒度；</li>
     *   <li><b>适用性约束</b>：{@code MODULE/STATUS/REQUEST_PATH} 仅作用于基于 {@code sys_operation_log} 的视角，
     *       {@code LOGIN_TYPE} 仅作用于登录视角，不匹配时退化为整窗序列（不下钻，避免跨表字段引用）；</li>
     *   <li><b>明细兜底</b>：{@code DURATION} 仅 JOB_EXEC 填充耗时分桶明细，其余维度明细为空表。</li>
     * </ul>
     *
     * @param query     既有报表查询（范围 / 类型 / 筛选沿用）
     * @param dimension 下钻维度
     * @param parent    父级取值（天桶形如 {@code "10-12"}/{@code "2026-10-12"}；模块编码 / 状态中文 / 登录方式 / 接口路径 / 耗时分桶标签）
     */
    public DrillResultView drill(ReportQuery query, DrillDimension dimension, String parent) {
        ReportRange.ResolvedWindow w =
                query.rangeType().resolve(LocalDateTime.now(), query.start(), query.end());

        Condition base = switch (query.type()) {
            case USAGE, CATEGORY, STATUS -> baseCondition(w.from(), w.to(), query.module(), query.success());
            case JOB_EXEC -> statCondition(SYS_JOB_LOG, "fire_time", w.from(), w.to(),
                    keywordCondition(ReportType.JOB_EXEC, query.keyword()));
            case LOGIN -> statCondition(SYS_LOGIN_LOG, "occurred_at", w.from(), w.to(),
                    keywordCondition(ReportType.LOGIN, query.keyword()));
            case API_CALL -> statCondition(SYS_OPERATION_LOG, "occurred_at", w.from(), w.to(),
                    keywordCondition(ReportType.API_CALL, query.keyword()));
        };

        Condition child = DSL.and(base, ReportDrillRules.parentCondition(query.type(), dimension, parent));

        List<ReportSeriesPointView> series;
        if (dimension == DrillDimension.TIME_DAY) {
            LocalDate day = ReportDrillRules.resolveDay(parent, w);
            ReportRange.ResolvedWindow dayWindow = new ReportRange.ResolvedWindow(
                    day.atStartOfDay(), day.atTime(23, 59, 59, 999_000_000), ReportRange.BucketMode.HOUR);
            series = buildSeriesFor(query.type(), dayWindow, child);
        } else {
            series = buildSeriesFor(query.type(), w, child);
        }

        ReportDetailTableView details =
                (dimension == DrillDimension.DURATION && query.type() == ReportType.JOB_EXEC)
                        ? jobExecDetailsInDuration(child)
                        : emptyDetails();

        return new DrillResultView(dimension.name(), parent,
                ReportDrillRules.drillTitle(query.type(), dimension, parent),
                query.rangeType().name(),
                w.from().format(WINDOW_FMT), w.to().format(WINDOW_FMT),
                series, details);
    }

    /** 按报表类型路由到对应的时间序列构建器（与 {@link #report} 同源，保证口径一致）。 */
    private List<ReportSeriesPointView> buildSeriesFor(ReportType type, ReportRange.ResolvedWindow w, Condition cond) {
        return switch (type) {
            case USAGE, CATEGORY, STATUS -> buildTrend(w, cond);
            case JOB_EXEC -> buildStatTrend(w, cond, SYS_JOB_LOG, "fire_time",
                    SYS_JOB_LOG.field("job_id", Long.class), jobFailedCond(SYS_JOB_LOG));
            case LOGIN -> buildStatTrend(w, cond, SYS_LOGIN_LOG, "occurred_at",
                    SYS_LOGIN_LOG.field("user_id", Long.class), loginFailedCond(SYS_LOGIN_LOG));
            case API_CALL -> buildStatTrend(w, cond, SYS_OPERATION_LOG, "occurred_at",
                    SYS_OPERATION_LOG.field("request_path", String.class), apiFailedCond(SYS_OPERATION_LOG));
        };
    }

    /** 耗时分桶明细（JOB_EXEC 下钻）：{@code cond} 已含 {@link #drill} 叠加的耗时分桶谓词，直接取最近 {@value #DETAIL_LIMIT} 条。 */
    private ReportDetailTableView jobExecDetailsInDuration(Condition cond) {
        var t = SYS_JOB_LOG;
        Condition c = cond;
        var rs = dsl.select(
                        t.field("job_name", String.class),
                        t.field("task_key", String.class),
                        t.field("fire_time", LocalDateTime.class),
                        t.field("duration_ms", Long.class),
                        t.field("status", String.class),
                        t.field("error_message", String.class))
                .from(t.table()).where(c)
                .orderBy(t.field("fire_time", LocalDateTime.class).desc())
                .limit(DETAIL_LIMIT)
                .fetch();
        List<ReportDetailTableView.Column> columns = List.of(
                col("jobName", "任务名称"), col("taskKey", "任务标识"), col("fireTime", "触发时间"),
                col("durationMs", "耗时(ms)"), col("status", "执行结果"), col("errorMessage", "错误信息"));
        List<Map<String, String>> rows = new ArrayList<>(rs.size());
        for (var r : rs) {
            Map<String, String> row = new LinkedHashMap<>();
            row.put("jobName", str(r.value1()));
            row.put("taskKey", str(r.value2()));
            row.put("fireTime", fmtTime(r.value3()));
            row.put("durationMs", r.value4() == null ? "" : String.valueOf(r.value4()));
            row.put("status", JOB_STATUS_SUCCESS.equals(r.value5()) ? "成功" : "失败");
            row.put("errorMessage", str(r.value6()));
            rows.add(row);
        }
        return new ReportDetailTableView(columns, rows);
    }

    // ==================================================================
    // 使用视角（USAGE / CATEGORY / STATUS）：基于 sys_operation_log
    // ==================================================================

    private ReportView buildUsageView(ReportQuery query, ReportRange.ResolvedWindow w) {
        ReportType type = query.type();
        Condition cond = baseCondition(w.from(), w.to(), query.module(), query.success());

        ReportSummaryView summary = buildSummary(cond);
        List<ReportSeriesPointView> trend = buildTrend(w, cond);
        List<ReportCategoryStatView> categoryStats =
                buildCategoryStats(cond, summary.totalVisits(), query.sortBy(), query.order());
        List<ReportStatusStatView> statusStats = buildStatusStats(cond, summary.totalVisits());

        return new ReportView(
                type.name(), type.getLabel(), query.rangeType().name(),
                w.from().format(WINDOW_FMT), w.to().format(WINDOW_FMT),
                summary, trend, categoryStats, statusStats, List.of(), emptyDetails());
    }

    private ReportSummaryView buildSummary(Condition cond) {
        var t = SYS_OPERATION_LOG;
        long total = SqlWriters.count(dsl, t, cond);
        if (total == 0) {
            return new ReportSummaryView(0L, 0L, 0.0, 0L, 0L, 0L, 0L, 0L);
        }
        long active = Optional.ofNullable(dsl
                        .select(DSL.countDistinct(t.field("operator_id", Long.class)))
                        .from(t.table()).where(cond)
                        .fetchOne(0, Long.class))
                .orElse(0L);
        long success = SqlWriters.count(dsl, t,
                DSL.and(cond, t.field("success", Integer.class).eq(1)));
        double rate = Math.round(success * 10000.0 / total) / 100.0;
        long modules = Optional.ofNullable(dsl
                        .select(DSL.countDistinct(t.field("module_code", String.class)))
                        .from(t.table()).where(cond)
                        .fetchOne(0, Long.class))
                .orElse(0L);
        BigDecimal avg = dsl.select(DSL.avg(t.field("duration_ms", Long.class)))
                .from(t.table()).where(cond)
                .fetchOne(0, BigDecimal.class);
        long avgMs = avg == null ? 0L : Math.round(avg.doubleValue());
        long maxMs = maxDuration(cond, t);
        long p95Ms = p95Duration(cond, t, total);
        return new ReportSummaryView(total, active, rate, modules, avgMs,
                total - success, maxMs, p95Ms);
    }

    private List<ReportSeriesPointView> buildTrend(ReportRange.ResolvedWindow w, Condition cond) {
        var t = SYS_OPERATION_LOG;
        Field<LocalDateTime> occurred = t.field("occurred_at", LocalDateTime.class);
        Field<Long> operatorId = t.field("operator_id", Long.class);

        if (w.bucketMode() == ReportRange.BucketMode.HOUR) {
            Field<Integer> bucket = DSL.field("HOUR({0})", Integer.class, occurred);
            Result<Record3<Integer, Integer, Integer>> rs = dsl
                    .select(bucket, DSL.count(), DSL.countDistinct(operatorId))
                    .from(t.table()).where(cond).groupBy(bucket).fetch();
            Map<Integer, long[]> map = new HashMap<>();
            for (Record3<Integer, Integer, Integer> r : rs) {
                map.put(r.value1(), new long[]{r.value2().longValue(), r.value3().longValue()});
            }
            return fillHourly(map);
        }
        // 按天分桶：MySQL DATE() 取时间戳的日期部分（项目目标库为 MySQL，使用方言函数模板）
        Field<LocalDate> bucket = DSL.field("DATE({0})", LocalDate.class, occurred);
        Result<Record3<LocalDate, Integer, Integer>> rs = dsl
                .select(bucket, DSL.count(), DSL.countDistinct(operatorId))
                .from(t.table()).where(cond).groupBy(bucket).fetch();
        Map<LocalDate, long[]> map = new HashMap<>();
        for (Record3<LocalDate, Integer, Integer> r : rs) {
            map.put(r.value1(), new long[]{r.value2().longValue(), r.value3().longValue()});
        }
        return fillDaily(w.from().toLocalDate(), w.to().toLocalDate(), map);
    }

    // ==================================================================
    // 定时任务执行统计（JOB_EXEC）：基于 sys_job_log
    // ==================================================================

    private ReportView buildJobExecView(ReportQuery query, ReportRange.ResolvedWindow w) {
        var t = SYS_JOB_LOG;
        Condition cond = statCondition(t, "fire_time", w.from(), w.to(),
                keywordCondition(query.type(), query.keyword()));

        long total = SqlWriters.count(dsl, t, cond);
        ReportSummaryView summary = jobExecSummary(cond, total);
        List<ReportSeriesPointView> trend = buildStatTrend(w, cond, t, "fire_time",
                t.field("job_id", Long.class), jobFailedCond(t));
        List<ReportDistributionView> distribution = durationDistribution(cond, t, total);
        ReportDetailTableView details = recentJobExecDetails(cond);
        List<ReportStatusStatView> statusStats = statusStatsOf(
                SqlWriters.count(dsl, t, DSL.and(cond, t.field("status", String.class).eq(JOB_STATUS_SUCCESS))),
                total - SqlWriters.count(dsl, t, DSL.and(cond, t.field("status", String.class).eq(JOB_STATUS_SUCCESS))));

        return new ReportView(ReportType.JOB_EXEC.name(), ReportType.JOB_EXEC.getLabel(),
                query.rangeType().name(), w.from().format(WINDOW_FMT), w.to().format(WINDOW_FMT),
                summary, trend, List.of(), statusStats, distribution, details);
    }

    private ReportSummaryView jobExecSummary(Condition cond, long total) {
        var t = SYS_JOB_LOG;
        if (total == 0) {
            return new ReportSummaryView(0L, 0L, 0.0, 0L, 0L, 0L, 0L, 0L);
        }
        long success = SqlWriters.count(dsl, t,
                DSL.and(cond, t.field("status", String.class).eq(JOB_STATUS_SUCCESS)));
        long failed = total - success;
        long jobs = Optional.ofNullable(dsl
                        .select(DSL.countDistinct(t.field("job_id", Long.class)))
                        .from(t.table()).where(cond)
                        .fetchOne(0, Long.class))
                .orElse(0L);
        double rate = Math.round(success * 10000.0 / total) / 100.0;
        return new ReportSummaryView(total, jobs, rate, 0L,
                avgDuration(cond, t), failed, maxDuration(cond, t), p95Duration(cond, t, total));
    }

    /** 最近执行明细：按触发时间倒序取 {@value #DETAIL_LIMIT} 条。 */
    private ReportDetailTableView recentJobExecDetails(Condition cond) {
        var t = SYS_JOB_LOG;
        var rs = dsl.select(
                        t.field("job_name", String.class),
                        t.field("task_key", String.class),
                        t.field("fire_time", LocalDateTime.class),
                        t.field("duration_ms", Long.class),
                        t.field("status", String.class),
                        t.field("error_message", String.class))
                .from(t.table()).where(cond)
                .orderBy(t.field("fire_time", LocalDateTime.class).desc())
                .limit(DETAIL_LIMIT)
                .fetch();
        List<ReportDetailTableView.Column> columns = List.of(
                col("jobName", "任务名称"), col("taskKey", "任务标识"), col("fireTime", "触发时间"),
                col("durationMs", "耗时(ms)"), col("status", "执行结果"), col("errorMessage", "错误信息"));
        List<Map<String, String>> rows = new ArrayList<>(rs.size());
        for (var r : rs) {
            Map<String, String> row = new LinkedHashMap<>();
            row.put("jobName", str(r.value1()));
            row.put("taskKey", str(r.value2()));
            row.put("fireTime", fmtTime(r.value3()));
            row.put("durationMs", r.value4() == null ? "" : String.valueOf(r.value4()));
            row.put("status", JOB_STATUS_SUCCESS.equals(r.value5()) ? "成功" : "失败");
            row.put("errorMessage", str(r.value6()));
            rows.add(row);
        }
        return new ReportDetailTableView(columns, rows);
    }

    // ==================================================================
    // 系统登录统计（LOGIN）：基于 sys_login_log
    // ==================================================================

    private ReportView buildLoginView(ReportQuery query, ReportRange.ResolvedWindow w) {
        var t = SYS_LOGIN_LOG;
        Condition cond = statCondition(t, "occurred_at", w.from(), w.to(),
                keywordCondition(query.type(), query.keyword()));

        long total = SqlWriters.count(dsl, t, cond);
        ReportSummaryView summary = loginSummary(cond, total);
        List<ReportSeriesPointView> trend = buildStatTrend(w, cond, t, "occurred_at",
                t.field("user_id", Long.class), loginFailedCond(t));
        List<ReportDistributionView> distribution = loginTypeDistribution(cond);
        ReportDetailTableView details = abnormalLoginDetails(cond);
        List<ReportStatusStatView> statusStats = statusStatsOf(
                SqlWriters.count(dsl, t, DSL.and(cond, t.field("result", String.class).eq(LOGIN_RESULT_SUCCESS))),
                total - SqlWriters.count(dsl, t, DSL.and(cond, t.field("result", String.class).eq(LOGIN_RESULT_SUCCESS))));

        return new ReportView(ReportType.LOGIN.name(), ReportType.LOGIN.getLabel(),
                query.rangeType().name(), w.from().format(WINDOW_FMT), w.to().format(WINDOW_FMT),
                summary, trend, List.of(), statusStats, distribution, details);
    }

    private ReportSummaryView loginSummary(Condition cond, long total) {
        var t = SYS_LOGIN_LOG;
        if (total == 0) {
            return new ReportSummaryView(0L, 0L, 0.0, 0L, 0L, 0L, 0L, 0L);
        }
        long success = SqlWriters.count(dsl, t,
                DSL.and(cond, t.field("result", String.class).eq(LOGIN_RESULT_SUCCESS)));
        long active = Optional.ofNullable(dsl
                        .select(DSL.countDistinct(t.field("user_id", Long.class)))
                        .from(t.table()).where(cond)
                        .fetchOne(0, Long.class))
                .orElse(0L);
        double rate = Math.round(success * 10000.0 / total) / 100.0;
        // 登录无耗时口径，avg/max/p95 记 0
        return new ReportSummaryView(total, active, rate, 0L, 0L, total - success, 0L, 0L);
    }

    /** 登录类型分布（PASSWORD → 密码登录，其余原样）。 */
    private List<ReportDistributionView> loginTypeDistribution(Condition cond) {
        var t = SYS_LOGIN_LOG;
        Field<String> loginType = t.field("login_type", String.class);
        Result<Record2<String, Integer>> rs = dsl
                .select(loginType, DSL.count())
                .from(t.table()).where(cond)
                .groupBy(loginType)
                .orderBy(DSL.count().desc())
                .fetch();
        long total = rs.stream().mapToLong(r -> r.value2().longValue()).sum();
        List<ReportDistributionView> out = new ArrayList<>(rs.size());
        for (Record2<String, Integer> r : rs) {
            String type = r.value1();
            String label = LOGIN_TYPE_PASSWORD_LABEL.equals(type) || "PASSWORD".equals(type)
                    ? LOGIN_TYPE_PASSWORD_LABEL : type;
            out.add(new ReportDistributionView(label, r.value2().longValue(), ratio(r.value2(), total)));
        }
        return out;
    }

    /** 异常登录记录：失败登录按时间倒序取 {@value #DETAIL_LIMIT} 条。 */
    private ReportDetailTableView abnormalLoginDetails(Condition cond) {
        var t = SYS_LOGIN_LOG;
        Condition failed = DSL.and(cond, loginFailedCond(t));
        var rs = dsl.select(
                        t.field("username", String.class),
                        t.field("failure_code", String.class),
                        t.field("login_type", String.class),
                        t.field("ip_address", String.class),
                        t.field("occurred_at", LocalDateTime.class))
                .from(t.table()).where(failed)
                .orderBy(t.field("occurred_at", LocalDateTime.class).desc())
                .limit(DETAIL_LIMIT)
                .fetch();
        List<ReportDetailTableView.Column> columns = List.of(
                col("username", "用户名"), col("failureCode", "失败码"), col("loginType", "登录方式"),
                col("ip", "IP 地址"), col("occurredAt", "发生时间"));
        List<Map<String, String>> rows = new ArrayList<>(rs.size());
        for (var r : rs) {
            Map<String, String> row = new LinkedHashMap<>();
            row.put("username", str(r.value1()));
            row.put("failureCode", str(r.value2()));
            row.put("loginType", LOGIN_TYPE_PASSWORD_LABEL.equals(r.value3()) || "PASSWORD".equals(r.value3())
                    ? LOGIN_TYPE_PASSWORD_LABEL : str(r.value3()));
            row.put("ip", str(r.value4()));
            row.put("occurredAt", fmtTime(r.value5()));
            rows.add(row);
        }
        return new ReportDetailTableView(columns, rows);
    }

    // ==================================================================
    // 接口调用统计（API_CALL）：基于 sys_operation_log
    // ==================================================================

    private ReportView buildApiCallView(ReportQuery query, ReportRange.ResolvedWindow w) {
        var t = SYS_OPERATION_LOG;
        Condition cond = statCondition(t, "occurred_at", w.from(), w.to(),
                keywordCondition(query.type(), query.keyword()));

        long total = SqlWriters.count(dsl, t, cond);
        ReportSummaryView summary = apiCallSummary(cond, total);
        List<ReportSeriesPointView> trend = buildStatTrend(w, cond, t, "occurred_at",
                t.field("request_path", String.class), apiFailedCond(t));
        List<ReportDistributionView> distribution = durationDistribution(cond, t, total);
        ReportDetailTableView details = topApiDetails(cond);
        List<ReportStatusStatView> statusStats = statusStatsOf(
                SqlWriters.count(dsl, t, DSL.and(cond, t.field("success", Integer.class).eq(1))),
                total - SqlWriters.count(dsl, t, DSL.and(cond, t.field("success", Integer.class).eq(1))));

        return new ReportView(ReportType.API_CALL.name(), ReportType.API_CALL.getLabel(),
                query.rangeType().name(), w.from().format(WINDOW_FMT), w.to().format(WINDOW_FMT),
                summary, trend, List.of(), statusStats, distribution, details);
    }

    private ReportSummaryView apiCallSummary(Condition cond, long total) {
        var t = SYS_OPERATION_LOG;
        if (total == 0) {
            return new ReportSummaryView(0L, 0L, 0.0, 0L, 0L, 0L, 0L, 0L);
        }
        long success = SqlWriters.count(dsl, t,
                DSL.and(cond, t.field("success", Integer.class).eq(1)));
        long endpoints = Optional.ofNullable(dsl
                        .select(DSL.countDistinct(t.field("request_path", String.class)))
                        .from(t.table()).where(cond)
                        .fetchOne(0, Long.class))
                .orElse(0L);
        double rate = Math.round(success * 10000.0 / total) / 100.0;
        return new ReportSummaryView(total, endpoints, rate, 0L,
                avgDuration(cond, t), total - success, maxDuration(cond, t), p95Duration(cond, t, total));
    }

    /** Top 接口明细：按请求路径+方法分组，按调用量倒序取 {@value #DETAIL_LIMIT} 条。 */
    private ReportDetailTableView topApiDetails(Condition cond) {
        var t = SYS_OPERATION_LOG;
        Field<String> path = t.field("request_path", String.class);
        Field<String> method = t.field("request_method", String.class);
        Field<Integer> calls = DSL.count();
        Field<BigDecimal> errors = DSL.sum(DSL.when(apiFailedCond(t), 1).otherwise(0));
        Field<BigDecimal> avgMs = DSL.avg(t.field("duration_ms", Long.class));
        var rs = dsl.select(path, method, calls, errors, avgMs)
                .from(t.table()).where(cond)
                .groupBy(path, method)
                .orderBy(calls.desc())
                .limit(DETAIL_LIMIT)
                .fetch();
        List<ReportDetailTableView.Column> columns = List.of(
                col("path", "接口路径"), col("method", "方法"), col("calls", "调用量"),
                col("errors", "错误数"), col("avgMs", "平均耗时(ms)"));
        List<Map<String, String>> rows = new ArrayList<>(rs.size());
        for (var r : rs) {
            Map<String, String> row = new LinkedHashMap<>();
            row.put("path", str(r.value1()));
            row.put("method", str(r.value2()));
            row.put("calls", String.valueOf(r.value3()));
            row.put("errors", String.valueOf(n(r.value4())));
            row.put("avgMs", r.value5() == null ? "0" : String.valueOf(Math.round(r.value5().doubleValue())));
            rows.add(row);
        }
        return new ReportDetailTableView(columns, rows);
    }

    // ==================================================================
    // 统计视角公共构件
    // ==================================================================

    /** 统计视角基础条件：租户口径 + 发生时间落在 [from, to] + 可选关键字。 */
    static Condition statCondition(TableRef t, String timeField, LocalDateTime from, LocalDateTime to,
                                    Condition keywordCond) {
        // 此处不能硬编码 tenant_id=0：强隔离开启时与 SqlWriters.count 的 withTenant 自动条件
        // 叠加为矛盾条件（报表恒为空），且裸 DSL 聚合查询会看错租户。口径统一交由
        // SqlWriters.withTenant 按当前租户作用域施加（与写入时的租户归属同源）。
        Condition c = DSL.and(
                SqlWriters.withTenant(t, null),
                t.field(timeField, LocalDateTime.class).ge(from),
                t.field(timeField, LocalDateTime.class).le(to));
        if (keywordCond != null) {
            c = DSL.and(c, keywordCond);
        }
        return c;
    }

    /**
     * 关键字筛选条件（纯函数，无 DB 依赖，便于单测）。
     *
     * <p>按报表类型作用于不同字段：JOB_EXEC→任务名、LOGIN→用户名、API_CALL→请求路径；
     * 使用视角（USAGE/CATEGORY/STATUS）无关键字口径，返回 null。SQL 通配符 {@code %} / {@code _}
     * 做转义，避免用户输入改变匹配语义。</p>
     */
    static Condition keywordCondition(ReportType type, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String escaped = keyword.trim().replace("%", "\\%").replace("_", "\\_");
        String pattern = "%" + escaped + "%";
        return switch (type) {
            case JOB_EXEC -> SYS_JOB_LOG.field("job_name", String.class).like(pattern, '\\');
            case LOGIN -> SYS_LOGIN_LOG.field("username", String.class).like(pattern, '\\');
            case API_CALL -> SYS_OPERATION_LOG.field("request_path", String.class).like(pattern, '\\');
            default -> null;
        };
    }

    /**
     * 统计视角趋势（连续序列补零）：每个桶输出 [主指标, 次指标, 失败数]。
     *
     * @param distinctField 次指标的去重字段（任务数 / 活跃用户 / 端点数）
     * @param failedCond    失败口径条件
     */
    private List<ReportSeriesPointView> buildStatTrend(ReportRange.ResolvedWindow w, Condition cond,
                                                     TableRef t, String timeField,
                                                     Field<?> distinctField, Condition failedCond) {
        Field<LocalDateTime> occurred = t.field(timeField, LocalDateTime.class);
        Field<BigDecimal> failedCnt = DSL.sum(DSL.when(failedCond, 1).otherwise(0));
        if (w.bucketMode() == ReportRange.BucketMode.HOUR) {
            Field<Integer> bucket = DSL.field("HOUR({0})", Integer.class, occurred);
            Result<Record4<Integer, Integer, Integer, BigDecimal>> rs = dsl
                    .select(bucket, DSL.count(), DSL.countDistinct(distinctField), failedCnt)
                    .from(t.table()).where(cond).groupBy(bucket).fetch();
            Map<Integer, long[]> map = new HashMap<>();
            for (Record4<Integer, Integer, Integer, BigDecimal> r : rs) {
                map.put(r.value1(), new long[]{
                        r.value2().longValue(), r.value3().longValue(), n(r.value4())});
            }
            return fillHourly(map);
        }
        Field<LocalDate> bucket = DSL.field("DATE({0})", LocalDate.class, occurred);
        Result<Record4<LocalDate, Integer, Integer, BigDecimal>> rs = dsl
                .select(bucket, DSL.count(), DSL.countDistinct(distinctField), failedCnt)
                .from(t.table()).where(cond).groupBy(bucket).fetch();
        Map<LocalDate, long[]> map = new HashMap<>();
        for (Record4<LocalDate, Integer, Integer, BigDecimal> r : rs) {
            map.put(r.value1(), new long[]{
                    r.value2().longValue(), r.value3().longValue(), n(r.value4())});
        }
        return fillDaily(w.from().toLocalDate(), w.to().toLocalDate(), map);
    }

    /** 成功 / 失败分布（统计视角复用）。 */
    private List<ReportStatusStatView> statusStatsOf(long success, long failure) {
        long total = success + failure;
        double sr = total == 0 ? 0.0 : Math.round(success * 1000.0 / total) / 10.0;
        double fr = total == 0 ? 0.0 : Math.round(failure * 1000.0 / total) / 10.0;
        return List.of(new ReportStatusStatView("成功", success, sr),
                new ReportStatusStatView("失败", failure, fr));
    }

    private static Condition jobFailedCond(TableRef t) {
        return t.field("status", String.class).eq(JOB_STATUS_FAILED);
    }

    private static Condition loginFailedCond(TableRef t) {
        return t.field("result", String.class).eq(LOGIN_RESULT_FAILURE);
    }

    private static Condition apiFailedCond(TableRef t) {
        return t.field("success", Integer.class).eq(0);
    }

    // ------------------------------------------------------------------
    // 耗时分布 / 平均 / 最大 / P95
    // ------------------------------------------------------------------

    /** 耗时分布：SQL 侧 CASE 聚合（避免大窗口全量拉取），标签见 {@link ReportStats#DURATION_LABELS}。 */
    private List<ReportDistributionView> durationDistribution(Condition cond, TableRef t, long total) {
        return toDistribution(durationCounts(cond, t));
    }

    private long[] durationCounts(Condition cond, TableRef t) {
        Field<Long> d = t.field("duration_ms", Long.class);
        List<Field<BigDecimal>> sums = List.of(
                DSL.sum(DSL.when(d.isNull(), 1).otherwise(0)),
                DSL.sum(DSL.when(d.isNotNull().and(d.lessThan(100L)), 1).otherwise(0)),
                DSL.sum(DSL.when(d.isNotNull().and(d.greaterOrEqual(100L).and(d.lessThan(500L))), 1).otherwise(0)),
                DSL.sum(DSL.when(d.isNotNull().and(d.greaterOrEqual(500L).and(d.lessThan(1000L))), 1).otherwise(0)),
                DSL.sum(DSL.when(d.isNotNull().and(d.greaterOrEqual(1000L).and(d.lessThan(5000L))), 1).otherwise(0)),
                DSL.sum(DSL.when(d.isNotNull().and(d.greaterOrEqual(5000L)), 1).otherwise(0)));
        var rec = dsl.select(sums).from(t.table()).where(cond).fetchOne();
        long[] counts = new long[6];
        if (rec != null) {
            for (int i = 0; i < 6; i++) {
                BigDecimal v = rec.get(i, BigDecimal.class);
                counts[i] = v == null ? 0L : v.longValue();
            }
        }
        return counts;
    }

    /**
     * 分布换算：委托 {@link ReportStats#toDistribution}（纯函数已抽离至 {@code report.domain.rule}）。
     *
     * @param counts 与 {@link ReportStats#DURATION_LABELS} 顺序一致的 6 个分桶计数
     */
    static List<ReportDistributionView> toDistribution(long[] counts) {
        return ReportStats.toDistribution(counts);
    }

    private long avgDuration(Condition cond, TableRef t) {
        BigDecimal avg = dsl.select(DSL.avg(t.field("duration_ms", Long.class)))
                .from(t.table()).where(cond)
                .fetchOne(0, BigDecimal.class);
        return avg == null ? 0L : Math.round(avg.doubleValue());
    }

    private long maxDuration(Condition cond, TableRef t) {
        Integer max = dsl.select(DSL.max(t.field("duration_ms", Long.class)))
                .from(t.table()).where(cond)
                .fetchOne(0, Integer.class);
        return max == null ? 0L : max.longValue();
    }

    /**
     * P95 耗时：样本 ≤ {@value #P95_MEMORY_LIMIT} 内存精确（最近秩法），否则退化为 max。
     * LOGIN 等无耗时字段的报表不调用本方法。
     */
    private long p95Duration(Condition cond, TableRef t, long total) {
        if (total == 0L) {
            return 0L;
        }
        if (total > P95_MEMORY_LIMIT) {
            return maxDuration(cond, t);
        }
        List<Long> durations = dsl.select(t.field("duration_ms", Long.class))
                .from(t.table()).where(cond)
                .fetch(r -> r.get(0, Long.class));
        return p95Of(durations);
    }

    /**
     * P95 计算：委托 {@link ReportStats#p95Of}（纯函数已抽离至 {@code report.domain.rule}）。
     */
    static long p95Of(List<Long> durations) {
        return ReportStats.p95Of(durations);
    }

    // ==================================================================
    // 类别（模块）维度 Top10 + 排序（使用视角）
    // ==================================================================

    private List<ReportCategoryStatView> buildCategoryStats(Condition cond, long total,
                                                          SortField sortBy, SortOrder order) {
        var t = SYS_OPERATION_LOG;
        Field<String> moduleCoalesced = DSL.coalesce(t.field("module_code", String.class), DSL.val("未知"));
        Result<Record2<String, Integer>> rs = dsl
                .select(moduleCoalesced, DSL.count())
                .from(t.table()).where(cond)
                .groupBy(moduleCoalesced)
                .fetch();
        List<ReportCategoryStatView> list = new ArrayList<>(rs.size());
        for (Record2<String, Integer> r : rs) {
            long c = r.value2().longValue();
            double ratio = total == 0 ? 0.0 : Math.round(c * 1000.0 / total) / 10.0;
            list.add(new ReportCategoryStatView(r.value1(), c, ratio));
        }
        Comparator<ReportCategoryStatView> cmp = switch (sortBy) {
            case COUNT -> Comparator.comparingLong(ReportCategoryStatView::count);
            case RATIO -> Comparator.comparingDouble(ReportCategoryStatView::ratio);
            case NAME -> Comparator.comparing(ReportCategoryStatView::moduleCode, String.CASE_INSENSITIVE_ORDER);
        };
        if (order == SortOrder.DESC) {
            cmp = cmp.reversed();
        }
        list.sort(cmp);
        return list.stream().limit(10).toList();
    }

    // ==================================================================
    // 状态维度（成功 / 失败，使用视角）
    // ==================================================================

    private List<ReportStatusStatView> buildStatusStats(Condition cond, long total) {
        var t = SYS_OPERATION_LOG;
        long success = SqlWriters.count(dsl, t,
                DSL.and(cond, t.field("success", Integer.class).eq(1)));
        long failure = SqlWriters.count(dsl, t,
                DSL.and(cond, t.field("success", Integer.class).eq(0)));
        double sr = total == 0 ? 0.0 : Math.round(success * 1000.0 / total) / 10.0;
        double fr = total == 0 ? 0.0 : Math.round(failure * 1000.0 / total) / 10.0;
        List<ReportStatusStatView> list = new ArrayList<>(2);
        list.add(new ReportStatusStatView("成功", success, sr));
        list.add(new ReportStatusStatView("失败", failure, fr));
        return list;
    }

    /** 时间窗基础条件：租户口径 + 发生时间落在 [from, to]，可选类别/状态筛选（使用视角）。 */
    static Condition baseCondition(LocalDateTime from, LocalDateTime to, String module, Boolean success) {
        var t = SYS_OPERATION_LOG;
        Condition c = DSL.and(
                SqlWriters.withTenant(t, null),
                t.field("occurred_at", LocalDateTime.class).ge(from),
                t.field("occurred_at", LocalDateTime.class).le(to));
        if (module != null && !module.isBlank()) {
            c = DSL.and(c, t.field("module_code", String.class).eq(module));
        }
        if (success != null) {
            c = DSL.and(c, t.field("success", Integer.class).eq(success ? 1 : 0));
        }
        return c;
    }

    // ==================================================================
    // 连续序列补零（纯函数）
    // ==================================================================

    /** 按 0–23 整点补零生成连续序列：委托 {@link ReportStats#fillHourly}。 */
    static List<ReportSeriesPointView> fillHourly(Map<Integer, long[]> agg) {
        return ReportStats.fillHourly(agg);
    }

    /** 按 [from, to] 连续日期补零生成序列：委托 {@link ReportStats#fillDaily}。 */
    static List<ReportSeriesPointView> fillDaily(LocalDate from, LocalDate to, Map<LocalDate, long[]> agg) {
        return ReportStats.fillDaily(from, to, agg);
    }

    // ==================================================================
    // 导出 CSV（行模型与序列化已抽至 report/export/ReportCsvWriter，
    // 转义/BOM/行尾统一走 common/export/CsvExporter；本类只做编排）
    // ==================================================================

    /** 导出 CSV：使用视角输出汇总+类别+状态+趋势四段；统计视角输出汇总+分布+明细+趋势四段。UTF-8 含 BOM。 */
    public ReportCsvView exportCsv(ReportQuery query) {
        ReportView vo = report(query);
        return new ReportCsvView(ReportCsvWriter.fileName(query, vo),
                ReportCsvWriter.toCsvBytes(ReportCsvWriter.lines(query, vo)));
    }

    // ==================================================================
    // 内部小工具
    // ==================================================================

    private static ReportDetailTableView emptyDetails() {
        return new ReportDetailTableView(List.of(), List.of());
    }

    private static ReportDetailTableView.Column col(String key, String label) {
        return new ReportDetailTableView.Column(key, label);
    }

    private static double ratio(Number count, long total) {
        return total == 0 ? 0.0 : Math.round(count.longValue() * 1000.0 / total) / 10.0;
    }

    private static long n(Number v) {
        return v == null ? 0L : v.longValue();
    }

    private static String str(String s) {
        return s == null ? "" : s;
    }

    private static String fmtTime(LocalDateTime t) {
        return t == null ? "" : t.format(DETAIL_TIME_FMT);
    }
}
