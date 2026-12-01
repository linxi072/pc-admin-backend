package com.acme.scaffold.workbench.dashboard.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.mybatis.dsl.Condition;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 看板模板浏览计数自增租户口径回归：incrementViewCount 为裸 update 直改
 * sys_dashboard_template（租户隔离表）且 id 来自 POST /{id}/view 路径参数、
 * 无前置装饰读取——强隔离开启时可直接误增跨租户模板的浏览计数。现条件经
 * SqlWriters.withTenant 装饰，跨租户 id 命中 0 行静默无副作用。
 */
class DashboardTemplateViewCountTenantScopeTest {

    @Test
    void viewCountConditionShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = DashboardTemplateService.viewCountCondition(7L);

            assertTrue(cond.sql().contains("id"),
                    "id 边界应保留：" + cond.sql());
            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时计数更新必须带租户过滤（裸 update 直改 sys_dashboard_template）：" + cond.sql());
            assertTrue(cond.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42）：" + cond.binds());
        }
    }

    @Test
    void viewCountConditionShouldNotFilterTenantWhenEnforcementOff() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(false);

            Condition cond = DashboardTemplateService.viewCountCondition(7L);

            assertFalse(cond.sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）：" + cond.sql());
            assertTrue(cond.binds().contains(7L),
                    "id 绑定不受隔离开关影响：" + cond.binds());
        }
    }
}
