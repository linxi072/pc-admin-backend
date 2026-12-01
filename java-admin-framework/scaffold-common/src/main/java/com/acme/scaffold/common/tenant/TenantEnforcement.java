package com.acme.scaffold.common.tenant;

import com.acme.scaffold.mybatis.dsl.SqlTables;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import lombok.extern.slf4j.Slf4j;

/**
 * 租户隔离强制策略（M19 P3）：集中裁决「某次数据访问是否应追加 tenant_id 约束」。
 *
 * <p>本类持有 {@link TenantProperties} 的静态快照（由 {@link #configure} 在应用启动时注入），
 * 供 {@code SqlWriters}（动态 DSL 唯一的 CRUD 入口）在构建每条 SQL 时统一调用，
 * 避免把隔离逻辑散落到各 Service。采用静态快照而非 Spring 注入，是因为
 * {@code SqlWriters} 是静态工具类，且所有查询最终都汇聚于此，单点裁决即可覆盖读/改/删/写。</p>
 *
 * <p><b>生效条件（全部满足才对给定表强制隔离）</b>：
 * <ol>
 *   <li>{@code app.tenant.enforce=true}（默认 false，需显式开启，避免对既有单租户数据与测试回归）；</li>
 *   <li>当前线程已设置租户作用域（{@link TenantContext#isSet()}）；未设置时不放行全表访问，
 *       而是收紧到配置默认租户并告警，异步任务应显式设置作用域；</li>
 *   <li>未处于 {@code @TenantIgnorable} 跨租户旁路（{@link TenantContext#isBypass()}）；</li>
 *   <li>目标表非「平台共享维表」（{@code app.tenant.platform-tables}）。</li>
 * </ol>
 *
 * <p><b>启动护栏</b>：当 {@code enforce=true} 时，应用启动期须通过 {@link #validateConfiguration()}
 * 校验配置自洽（默认租户合法、平台维表非空），否则 fail-fast 阻止「配置不全却开启强制隔离」上线。
 * 由 framework 模块的 {@code TenantEnforcementValidator}（{@code CommandLineRunner}）在启动时调用。</p>
 */
@Slf4j
public final class TenantEnforcement {

    /**
     * 无作用域告警节流窗口（毫秒）。历史实现为全局一次性告警（AtomicBoolean）：
     * {@code shouldEnforce} 位于每次数据访问的裁决热路径，首个瞬态命中（如启动期探测）
     * 即永久静音后续告警——异步任务真正漏设作用域时运维反而无从感知。改为时间窗节流：
     * 窗口内重复命中仅累计抑制计数，告警正文携带累计抑制数（与既有节流先例
     * {@code OrderedKafkaConsumer} 提交失败「10s 内仅告警一次，累计 N 次」同型，
     * 按热路径频率放宽到 60s）。
     */
    static final long NO_SCOPE_WARN_INTERVAL_MILLIS = 60_000L;

    /** 上次无作用域告警的时刻（毫秒），节流基准。 */
    private static final AtomicLong LAST_NO_SCOPE_WARN_AT = new AtomicLong();

    /** 节流窗口内被抑制的无作用域命中次数（观测用，随下次告警一并输出）。 */
    private static final LongAdder NO_SCOPE_SUPPRESSED = new LongAdder();
    private static volatile TenantProperties properties;

    /**
     * 平台共享维表基线（与 {@link TenantProperties} 默认列表一致）。
     * 这些表的读取路径与缓存键均按「无租户过滤」实现——enforce=true 时缺失任一即配置漂移，
     * 查询将被错误地追加 tenant_id 过滤（平台数据不可见 / 缓存键与查询口径分裂），启动期 fail-fast。
     */
    private static final List<String> REQUIRED_SHARED_TABLES = List.of(
            "sys_tenant", "sys_menu", "sys_dict_type", "sys_dict_data", "sys_config", "sys_api_resource");

    /** SqlTables 目录内全部表名缓存（反射扫描一次），用于 platform-tables 拼写漂移检测。 */
    private static volatile Set<String> knownTableNames;

    private TenantEnforcement() {
    }

    /** 应用启动时注入配置快照（幂等，最后一次调用生效）。 */
    public static void configure(TenantProperties props) {
        properties = props;
    }

    /** 强制隔离总开关是否开启。 */
    public static boolean isEnabled() {
        return properties != null && properties.isEnforce();
    }

    /** 配置快照是否已注入（非 null）。 */
    public static boolean isConfigured() {
        return properties != null;
    }

    /**
     * 校验隔离配置的自洽性（开启 enforce 前的启动护栏）。
     *
     * <p>仅当 {@code enforce=true} 时执行严格校验；{@code enforce=false} 时直接放行
     * （隔离实际不生效，无需校验，避免对既有单租户部署造成启动失败）。</p>
     *
     * <p>校验项：
     * <ol>
     *   <li>配置快照必须已注入（{@code configure} 已调用）；</li>
     *   <li>{@code defaultTenantId} 必须合法（非负长整型，不能为 null）；</li>
     *   <li>{@code platform-tables} 平台共享维表列表必须非空，否则平台维表会被错误地追加 tenant_id 过滤而不可见；</li>
     *   <li>{@code platform-tables} 必须包含全部平台共享维表基线（{@link #REQUIRED_SHARED_TABLES}）：
     *       这些表的读取路径与缓存键均按「无租户过滤」实现，缺失即配置漂移（fail-fast）；</li>
     *   <li>{@code platform-tables} 中出现在 {@code SqlTables} 目录外的表名仅告警（疑似拼写漂移，
     *       不阻断启动——目录外表名不影响既有查询的豁免判断）。</li>
     * </ol>
     *
     * @throws IllegalStateException 当 {@code enforce=true} 但配置不自洽，提示含可操作的修正建议
     */
    public static void validateConfiguration() {
        if (!isEnabled()) {
            return;
        }
        TenantProperties props = properties;
        if (props == null) {
            throw new IllegalStateException(
                    "租户隔离已开启(enforce=true)但配置未注入：请在应用启动时调用 TenantEnforcement.configure("
                            + "tenantProperties) 注入 app.tenant 配置");
        }
        if (!TenantRules.isValidTenantId(props.getDefaultTenantId())) {
            throw new IllegalStateException(
                    "租户隔离已开启(enforce=true)但 defaultTenantId 非法（" + props.getDefaultTenantId()
                            + "）：必须为非负长整型，建议设为平台租户 " + TenantRules.PLATFORM_TENANT_ID);
        }
        List<String> platformTables = props.getPlatformTables();
        if (platformTables == null || platformTables.isEmpty()) {
            throw new IllegalStateException(
                    "租户隔离已开启(enforce=true)但 platform-tables 为空：平台共享维表（sys_tenant/sys_menu/"
                            + "sys_dict_type/sys_dict_data/sys_config/sys_api_resource）必须纳入豁免列表，"
                            + "否则将错误地对平台维表追加 tenant_id 过滤，导致平台数据不可见");
        }
        Set<String> configured = new HashSet<>(platformTables);
        List<String> missingShared = REQUIRED_SHARED_TABLES.stream()
                .filter(t -> !configured.contains(t)).toList();
        if (!missingShared.isEmpty()) {
            throw new IllegalStateException(
                    "租户隔离已开启(enforce=true)但 platform-tables 缺失平台共享维表 " + missingShared
                            + "：这些表的读取路径与缓存键均按「无租户过滤」实现，缺失将被错误地追加 "
                            + "tenant_id 过滤（平台数据不可见 / 缓存键与查询口径分裂）。"
                            + "如确需对某表启用行级隔离，必须先同步调整相应查询与缓存键实现，再将其移出豁免列表");
        }
        List<String> unknown = platformTables.stream()
                .filter(t -> !knownTableNames().contains(t)).toList();
        if (!unknown.isEmpty()) {
            log.warn("platform-tables 包含 SqlTables 目录中不存在的表名 {}：疑似拼写漂移，"
                    + "该条目不会匹配任何实际查询的豁免判断，请核对修正", unknown);
        }
    }

    /** SqlTables 目录内全部表名（反射扫描静态 TableRef 常量并缓存，结果不可变）。 */
    private static Set<String> knownTableNames() {
        Set<String> cached = knownTableNames;
        if (cached == null) {
            Set<String> scanned = new HashSet<>();
            for (Field f : SqlTables.class.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && f.getType() == SqlTables.TableRef.class) {
                    try {
                        scanned.add(((SqlTables.TableRef) f.get(null)).name());
                    } catch (IllegalAccessException e) {
                        // public static final 字段不会发生；防御性跳过
                    }
                }
            }
            cached = Set.copyOf(scanned);
            knownTableNames = cached;
        }
        return cached;
    }

    /**
     * 无作用域告警节流裁决（包级可见供测试）：距上次告警超过 {@link #NO_SCOPE_WARN_INTERVAL_MILLIS}
     * 则放行本次并记录时刻；否则累计抑制计数并抑制。并发竞态下 CAS 失败视为「他线程刚告警」，
     * 同样计入抑制，保证告警频率严格受限。
     *
     * @param nowMillis 当前时刻（毫秒），由调用方传入以便离线测试
     * @return true=应输出告警
     */
    static boolean shouldWarnNoScope(long nowMillis) {
        long last = LAST_NO_SCOPE_WARN_AT.get();
        if (nowMillis - last >= NO_SCOPE_WARN_INTERVAL_MILLIS
                && LAST_NO_SCOPE_WARN_AT.compareAndSet(last, nowMillis)) {
            return true;
        }
        NO_SCOPE_SUPPRESSED.increment();
        return false;
    }

    /** @return 节流窗口内被抑制的无作用域告警累计次数（可观测）。 */
    public static long noScopeWarnSuppressedCount() {
        return NO_SCOPE_SUPPRESSED.sum();
    }

    /** 重置无作用域告警节流状态（仅供测试隔离，生产代码不得调用）。 */
    static void resetNoScopeWarnStateForTest() {
        LAST_NO_SCOPE_WARN_AT.set(0L);
        NO_SCOPE_SUPPRESSED.reset();
    }

    /**
     * 是否对给定表名施加 tenant_id 隔离。
     *
     * @param tableName 目标表名（小写 snake_case），可为 null（null 视为不隔离）
     */
    public static boolean shouldEnforce(String tableName) {
        if (!isEnabled()) {
            return false;
        }
        TenantContext.TenantScope scope = TenantContext.current();
        if (scope == null) {
            if (shouldWarnNoScope(System.currentTimeMillis())) {
                log.warn("租户隔离已开启(enforce=true)但未设置 TenantContext：数据访问按默认租户 {} 收紧，"
                                + "异步任务/定时任务应显式设置作用域（{}s 内已抑制 {} 次同类告警）",
                        defaultTenantId(), NO_SCOPE_WARN_INTERVAL_MILLIS / 1000,
                        NO_SCOPE_SUPPRESSED.sum());
            }
        } else if (scope.bypass()) {
            return false;
        }
        List<String> platformTables = properties.getPlatformTables();
        if (tableName != null && platformTables != null && platformTables.contains(tableName)) {
            return false;
        }
        return true;
    }

    /**
     * 当前生效租户 ID：优先取显式作用域；强制隔离开启但无作用域时收紧到配置默认租户。
     * 隔离关闭且无作用域时仍走严格模式抛异常，保持既有调用契约。
     */
    public static long currentTenantId() {
        TenantContext.TenantScope scope = TenantContext.current();
        if (scope != null) {
            return scope.tenantId();
        }
        return isEnabled() ? defaultTenantId() : TenantContext.requireTenantId();
    }

    private static long defaultTenantId() {
        TenantProperties props = properties;
        Long id = props == null ? null : props.getDefaultTenantId();
        if (!TenantRules.isValidTenantId(id)) {
            throw new IllegalStateException("租户隔离已开启(enforce=true)但未设置 TenantContext，"
                    + "且配置默认租户 ID 非法：" + id + "；请设置 TenantContext 或修正 app.tenant.default-tenant-id");
        }
        return id;
    }
}
