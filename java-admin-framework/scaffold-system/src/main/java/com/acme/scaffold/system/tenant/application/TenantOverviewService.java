package com.acme.scaffold.system.tenant.application;

import com.acme.scaffold.common.tenant.TenantIsolationAuditReport;
import com.acme.scaffold.common.tenant.TenantIsolationAuditRules;
import com.acme.scaffold.common.tenant.TenantProperties;
import com.acme.scaffold.mybatis.dsl.TenantTables;
import com.acme.scaffold.system.tenant.dto.TenantDataOverview;
import com.acme.scaffold.system.tenant.dto.TenantOverviewItem;
import com.acme.scaffold.system.tenant.dto.TenantOverviewView;
import com.acme.scaffold.system.tenant.dto.TenantView;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 跨租户运营总览服务（M46 只读聚合）。
 *
 * <p>将分散在多个端点的多租户运行状态聚合成单一只读快照，供运营一眼看清：
 * enforce 开关、租户清单与启用数、每租户数据量、存量隔离自检结论。
 * 各子源独立 fail-open——任一来源异常时回落默认值（空列表 / null 报告），
 * 不让单点故障阻断整页加载（与 M45 自检服务的稳健性策略一致）。</p>
 *
 * <p>本服务不直接标注 {@code @TenantIgnorable}：跨租户旁路由入口
 * {@code TenantOverviewController#overview()} 声明（与 {@code TenantGovernanceController} 同口径），
 * 切面在方法执行期置位 {@code TenantContext#isBypass()}，使下游各业务表统计与
 * {@code TenantIsolationAuditService#scanViolations()} 均获得全量可见性。
 * 若脱离该入口直接调用本服务，强制租户隔离开启时跨租户统计会被收敛为当前租户数据。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantOverviewService {

    private final TenantService tenantService;
    private final TenantGovernanceService governanceService;
    private final TenantIsolationAuditService isolationAuditService;
    private final TenantProperties tenantProperties;

    /**
     * 构建运营总览快照。
     */
    public TenantOverviewView buildOverview() {
        // 1) 租户列表（元数据）
        List<TenantView> tenants = safe(() -> tenantService.list(), List.<TenantView>of());
        // 2) 每租户数据概览（各业务表行数）
        Map<Long, TenantDataOverview> dataByTenant = new HashMap<>();
        for (TenantDataOverview d : safe(() -> governanceService.dataOverview(), List.<TenantDataOverview>of())) {
            dataByTenant.put(d.tenantId(), d);
        }
        // 3) 每租户用户数（sys_user 按 tenant_id 聚合，fail-open 并防 null 回落）
        Map<Long, Long> rawUserCounts = safe(() -> governanceService.userCountByTenant(), Map.<Long, Long>of());
        Map<Long, Long> userCountByTenant = rawUserCounts == null ? Map.of() : rawUserCounts;
        // 4) 存量隔离自检（M45 报告）
        TenantIsolationAuditReport audit = safe(() ->
                TenantIsolationAuditRules.audit(
                        isolationAuditService.scanViolations(),
                        TenantTables.businessTableNames().size()),
                null);

        // 5) 组装每租户摘要 + 全局汇总
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expiringBoundary = now.plusDays(30);
        List<TenantOverviewItem> items = new ArrayList<>();
        long totalUserCount = 0L;
        int expiringSoonCount = 0;
        int disabledTenantCount = 0;
        for (TenantView t : tenants) {
            TenantDataOverview d = dataByTenant.get(t.id());
            long userCount = userCountByTenant.getOrDefault(t.id(), 0L);
            boolean expiringSoon = t.expireAt() != null && !t.expireAt().isAfter(expiringBoundary);
            if ("DISABLED".equals(t.status())) {
                disabledTenantCount++;
            }
            if (expiringSoon) {
                expiringSoonCount++;
            }
            totalUserCount += userCount;
            items.add(new TenantOverviewItem(
                    t.id(), t.tenantCode(), t.tenantName(), t.status(), t.expireAt(),
                    d == null ? 0L : d.totalRows(), userCount, expiringSoon,
                    d == null ? Map.of() : d.tableCounts()));
        }

        long enabled = tenants.stream().filter(t -> "ENABLED".equals(t.status())).count();
        return new TenantOverviewView(
                tenantProperties.isEnforce(),
                tenants.size(),
                (int) enabled,
                TenantTables.businessTableNames().size(),
                totalUserCount,
                expiringSoonCount,
                disabledTenantCount,
                audit,
                items,
                now);
    }

    /**
     * 子源 fail-open 包装：执行失败时回落 {@code fallback}，并记录告警，
     * 避免单点异常阻断整页总览。
     */
    private static <T> T safe(Supplier<T> supplier, T fallback) {
        try {
            return supplier.get();
        } catch (Exception e) {
            log.warn("运营总览子源聚合失败，回落默认值：{}", e.toString());
            return fallback;
        }
    }
}
