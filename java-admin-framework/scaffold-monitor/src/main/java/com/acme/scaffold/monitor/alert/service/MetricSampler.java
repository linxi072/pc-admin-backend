package com.acme.scaffold.monitor.alert.service;

import com.acme.scaffold.monitor.alert.rules.AlertRuleRules.MetricKey;
import com.acme.scaffold.monitor.domain.ServerMetrics;
import com.acme.scaffold.monitor.service.MonitorService;
import com.acme.scaffold.monitor.service.NPlusOneService;
import com.acme.scaffold.monitor.service.RuntimeMetricsCollector;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 指标采样器：将各类实时运行指标归一成 {@code Map<MetricKey.code, BigDecimal>}，供规则引擎比较。
 *
 * <p>指标来源：
 * <ul>
 *   <li>CPU / 内存 / 磁盘使用率、线程数：{@link RuntimeMetricsCollector#snapshot()}（JVM/OS MXBean，零外部依赖）；</li>
 *   <li>N+1 疑似数：{@link NPlusOneService#status()} 当前留存条数；</li>
 *   <li>在线用户数：{@link MonitorService#onlineSummary()}；</li>
 *   <li>近 10 分钟错误日志数：审计日志（success=0）计数。</li>
 * </ul>
 *
 * <p>任一指标采集失败（如容器不支持 CPU 采样返回 null）返回 {@code null}，
 * 规则引擎对 null 一律视为「不触发」，避免缺失指标误报。</p>
 */
@Slf4j
@Component
public class MetricSampler {

    /** 错误日志统计窗口（分钟）：规则命中「错误数」类指标时按此窗口计数。 */
    private static final int ERROR_LOG_WINDOW_MINUTES = 10;

    private final RuntimeMetricsCollector collector;
    private final NPlusOneService nPlusOneService;
    private final MonitorService monitorService;
    private final DSLContext dsl;

    public MetricSampler(RuntimeMetricsCollector collector, NPlusOneService nPlusOneService,
                         MonitorService monitorService, DSLContext dsl) {
        this.collector = collector;
        this.nPlusOneService = nPlusOneService;
        this.monitorService = monitorService;
        this.dsl = dsl;
    }

    /**
     * 采样单个指标当前值。
     *
     * @param key 指标键（枚举），非法值返回 null
     * @return 当前值（BigDecimal）；不支持/采集失败返回 null
     */
    public BigDecimal sample(MetricKey key) {
        if (key == null) {
            return null;
        }
        try {
            return extract(key, collector.snapshot());
        } catch (Exception e) {
            log.warn("指标采样失败 key={}", key, e);
            return null;
        }
    }

    /**
     * 单次采样全部指标（供一轮规则评估复用）。
     *
     * <p>{@link RuntimeMetricsCollector#snapshot()} 的 CPU 采样含 200ms 阻塞间隔；
     * 若逐条规则各自采样，R 条规则将串行阻塞 200ms × R 并重复执行错误日志聚合查询。
     * 一轮评估只调用一次本方法，任一指标采集失败仅置 null 而不影响其余指标。</p>
     */
    public Map<MetricKey, BigDecimal> sampleAll() {
        Map<MetricKey, BigDecimal> values = new EnumMap<>(MetricKey.class);
        ServerMetrics snapshot;
        try {
            snapshot = collector.snapshot();
        } catch (Exception e) {
            log.warn("运行指标快照采集失败", e);
            snapshot = null;
        }
        for (MetricKey key : MetricKey.values()) {
            try {
                values.put(key, snapshot == null ? null : extract(key, snapshot));
            } catch (Exception e) {
                log.warn("指标采样失败 key={}", key, e);
                values.put(key, null);
            }
        }
        return values;
    }

    private BigDecimal extract(MetricKey key, ServerMetrics m) {
        return switch (key) {
            case CPU_USAGE -> m.getCpuUsage();
            case MEMORY_USAGE -> m.getMemoryUsage();
            case DISK_USAGE -> m.getDiskUsage();
            case THREAD_COUNT -> m.getThreadCount() == null ? null : BigDecimal.valueOf(m.getThreadCount());
            case NPLUS1_COUNT -> BigDecimal.valueOf(nPlusOneService.status().registrySize());
            case ONLINE_USERS -> onlineUsers();
            case ERROR_LOG_COUNT -> BigDecimal.valueOf(countErrorLogs());
        };
    }

    private BigDecimal onlineUsers() {
        var summary = monitorService.onlineSummary();
        Object o = summary == null ? null : summary.get("onlineUsers");
        return o instanceof Number n ? BigDecimal.valueOf(n.longValue()) : BigDecimal.ZERO;
    }

    private long countErrorLogs() {
        Long count = dsl.selectCount()
                .from(SqlTables.SYS_OPERATION_LOG.table())
                // 与审计写入租户作用域保持一致，避免强制隔离下把其他租户的错误日志计入本租户告警
                .where(SqlWriters.withTenant(SqlTables.SYS_OPERATION_LOG,
                        SqlTables.SYS_OPERATION_LOG.field("success", Integer.class).eq(0)))
                .and(SqlTables.SYS_OPERATION_LOG.field("occurred_at", LocalDateTime.class)
                        .ge(LocalDateTime.now().minusMinutes(ERROR_LOG_WINDOW_MINUTES)))
                .fetchOne(0, Long.class);
        return count == null ? 0L : count;
    }
}
