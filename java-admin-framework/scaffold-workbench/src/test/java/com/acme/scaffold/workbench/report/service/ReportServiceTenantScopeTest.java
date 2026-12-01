package com.acme.scaffold.workbench.report.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 报表聚合租户口径回归：statCondition / baseCondition 不得硬编码 tenant_id=0——
 * 强隔离开启时硬编码与 SqlWriters.count 内部 withTenant 自动条件叠加为矛盾条件
 * （报表恒为空），且裸 DSL 聚合查询会把其他租户的日志错误收敛到平台租户。
 * 口径统一交由 SqlWriters.withTenant 按当前租户作用域施加（与日志写入归属同源）。
 */
class ReportServiceTenantScopeTest {

    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 1, 23, 59, 59);

    @Test
    void baseConditionShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = ReportService.baseCondition(FROM, TO, null, null);

            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时聚合条件必须带租户过滤：" + cond.sql());
            assertTrue(cond.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42），而非硬编码 0：" + cond.binds());
        }
    }

    @Test
    void statConditionShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(7L);

            Condition cond = ReportService.statCondition(
                    SqlTables.SYS_JOB_LOG, "fire_time", FROM, TO, null);

            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时聚合条件必须带租户过滤：" + cond.sql());
            assertTrue(cond.binds().contains(7L),
                    "租户过滤应绑定任务日志所属租户口径（7）：" + cond.binds());
            assertTrue(cond.sql().contains("fire_time"),
                    "时间窗过滤应保留：" + cond.sql());
        }
    }

    @Test
    void conditionsShouldNotHardcodeTenantWhenEnforcementOff() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(false);

            Condition base = ReportService.baseCondition(FROM, TO, null, null);
            Condition stat = ReportService.statCondition(
                    SqlTables.SYS_OPERATION_LOG, "occurred_at", FROM, TO, null);

            assertFalse(base.sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）：" + base.sql());
            assertFalse(stat.sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）：" + stat.sql());
            assertTrue(base.sql().contains("occurred_at"),
                    "时间窗过滤应保留：" + base.sql());
        }
    }
}
