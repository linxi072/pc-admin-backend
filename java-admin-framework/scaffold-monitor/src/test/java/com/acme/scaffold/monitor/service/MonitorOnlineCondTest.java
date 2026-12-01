package com.acme.scaffold.monitor.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.mybatis.dsl.Condition;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 在线统计租户口径回归：onlineSummary 为裸 DSL 聚合（selectCount / selectDistinct），
 * 不经 SqlWriters 的自动隔离——此前无租户过滤，强隔离开启时在线令牌/会话/用户数跨租户
 * 汇总，与 onlineSessions 列表路径（fetchTop 自动隔离）口径漂移。
 */
class MonitorOnlineCondTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 12, 0);

    @Test
    void onlineActiveCondShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = MonitorService.onlineActiveCond(NOW);

            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时在线统计条件必须带租户过滤（裸聚合查询）：" + cond.sql());
            assertTrue(cond.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42）：" + cond.binds());
            assertTrue(cond.sql().contains("expires_at"), "有效期过滤应保留：" + cond.sql());
        }
    }

    @Test
    void onlineActiveCondShouldNotFilterTenantWhenEnforcementOff() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(false);

            Condition cond = MonitorService.onlineActiveCond(NOW);

            assertFalse(cond.sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）：" + cond.sql());
        }
    }
}
