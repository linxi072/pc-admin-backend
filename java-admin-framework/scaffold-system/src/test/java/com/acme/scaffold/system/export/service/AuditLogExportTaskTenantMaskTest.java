package com.acme.scaffold.system.export.service;

import com.acme.scaffold.common.api.domain.PageResult;
import com.acme.scaffold.common.audit.AuditLogService;
import com.acme.scaffold.common.audit.AuditLogView;
import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.system.maskstrategy.domain.model.SysMaskStrategy;
import com.acme.scaffold.system.maskstrategy.service.MaskStrategyService;
import com.acme.scaffold.system.maskstrategy.service.MaskStrategyResolver;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 审计日志导出脱敏策略按当前发起人解析回归（R70）。
 *
 * <p>历史实现硬编码 {@code EXPORT_TENANT=0L} + 空 {@code roles} 解析 {@code audit.ip}
 * 脱敏策略：租户级策略被忽略、策略中心的角色豁免永不生效，与「脱敏策略中心集中管控
 * 脱敏算法与豁免」的设计意图矛盾。修复后经 {@link MaskStrategyResolver#resolveForCurrentUser}
 * 按当前导出发起人（SecurityContext 主体）解析；无主体系统级场景回落平台租户(0)且无
 * 豁免角色，与旧行为兼容。</p>
 */
class AuditLogExportTaskTenantMaskTest {

    /** 测试用原始 IP（视图层已按 maskIp 掩码为 {@value #MASKED}）。 */
    private static final String IP = "10.0.0.1";
    /** maskIp("10.0.0.1") 的输出，作为「仍被脱敏」的判定基准。 */
    private static final String MASKED = "10.0.*.*";

    @Test
    void tenantStrategyAndRoleExemptionTakeEffect() {
        SysMaskStrategy tenant = strategy(7L, "ROLE_EXEMPT", "tenant-admin", "IP");
        CurrentPrincipal principal = principal(7L, Set.of("tenant-admin"));
        String ip = ipColumn(task(principal, List.of(), List.of(tenant)));
        // 豁免角色命中 → 策略中心显式放行（视图级已掩码值原样透传；旧实现此处必为再掩码）
        assertEquals(IP, ip);
    }

    @Test
    void nonExemptRoleStillMasked() {
        SysMaskStrategy tenant = strategy(7L, "ROLE_EXEMPT", "tenant-admin", "IP");
        CurrentPrincipal principal = principal(7L, Set.of("other-role"));
        assertEquals(MASKED, ipColumn(task(principal, List.of(), List.of(tenant))));
    }

    @Test
    void platformDefaultAppliesWhenTenantHasNoStrategy() {
        SysMaskStrategy platform = strategy(0L, "ALL", null, "IP");
        CurrentPrincipal principal = principal(7L, Set.of("tenant-admin"));
        assertEquals(MASKED, ipColumn(task(principal, List.of(platform), List.of())));
    }

    @Test
    void noPrincipalFallsBackToPlatformTenantWithoutExemption() {
        SysMaskStrategy platform = strategy(0L, "ROLE_EXEMPT", "tenant-admin", "IP");
        String ip = ipColumn(task(null, List.of(platform), List.of()));
        // 无主体（系统级调用）回落平台租户且无豁免角色 → 仍脱敏，与旧行为兼容
        assertEquals(MASKED, ip);
    }

    @Test
    void noStrategyFallsBackToDefaultIpMask() {
        CurrentPrincipal principal = principal(7L, Set.of("tenant-admin"));
        assertEquals(MASKED, ipColumn(task(principal, List.of(), List.of())));
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    private static CurrentPrincipal principal(long tenantId, Set<String> roles) {
        return new CurrentPrincipal(1L, "admin", "Admin", tenantId, "web", 1, roles, Set.of());
    }

    private static SysMaskStrategy strategy(long tenantId, String scope, String exemptRoles, String type) {
        SysMaskStrategy s = new SysMaskStrategy();
        s.setTenantId(tenantId);
        s.setFieldKey("audit.ip");
        s.setSensitiveType(type);
        s.setApplyScope(scope);
        s.setExemptRoles(exemptRoles);
        s.setPriority(10);
        s.setEnabled(1);
        return s;
    }

    private static AuditLogView view() {
        return new AuditLogView(1L, "system", "LOGIN", "登录", 1L, "alice", "GET", "/api/system/health",
                "req", "res", "0", 10L, IP, "trace-1", true, LocalDateTime.of(2026, 12, 1, 10, 0));
    }

    private static AuditLogExportTask task(CurrentPrincipal principal,
                                           List<SysMaskStrategy> platform,
                                           List<SysMaskStrategy> tenant7) {
        MaskStrategyService service = mock(MaskStrategyService.class);
        when(service.activeStrategies(0L)).thenReturn(platform);
        when(service.activeStrategies(7L)).thenReturn(tenant7);
        SecurityContextFacade facade = new SecurityContextFacade() {
            @Override
            public Optional<CurrentPrincipal> getCurrentPrincipal() {
                return Optional.ofNullable(principal);
            }

            @Override
            public CurrentPrincipal requireCurrentPrincipal() {
                return principal;
            }
        };
        AuditLogService auditLogService = mock(AuditLogService.class);
        when(auditLogService.query(any(), eq(false)))
                .thenReturn(PageResult.of(1, 10_000, 1, List.of(view())));
        return new AuditLogExportTask(auditLogService, new MaskStrategyResolver(service), facade);
    }

    private static String ipColumn(AuditLogExportTask task) {
        List<List<String>> rows = task.rows(Map.of());
        return rows.get(0).get(5);
    }
}
