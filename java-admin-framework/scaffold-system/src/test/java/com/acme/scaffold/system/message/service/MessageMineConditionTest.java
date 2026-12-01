package com.acme.scaffold.system.message.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.mybatis.dsl.Condition;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 站内信收件箱偏移分页租户口径回归：pageMine 的分页明细为裸投影查询（dsl.select 直查
 * sys_message_receipt），不经 SqlWriters 读方法的 withTenant 自动隔离——筛选条件必须自带
 * 租户过滤，否则强隔离开启时明细逃逸租户作用域，且与计数（原经 SqlWriters.count 自动装饰）
 * 口径分裂。现计数与明细共用 {@link MessageService#mineCondition} 产出的「已装饰」条件
 * （计数走 countGlobal 承接，避免谓词重复追加）。
 */
class MessageMineConditionTest {

    @Test
    void mineConditionShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = MessageService.mineCondition(7L, false);

            assertTrue(cond.sql().contains("user_id"),
                    "user_id 边界应保留（仅返回本人收件）：" + cond.sql());
            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时收件明细条件必须带租户过滤（明细为裸投影查询）：" + cond.sql());
            assertTrue(cond.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42）：" + cond.binds());
            assertTrue(cond.binds().contains(7L),
                    "user_id 边界应绑定当前用户 ID（7）：" + cond.binds());
        }
    }

    @Test
    void mineConditionShouldNotFilterTenantWhenEnforcementOff() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(false);

            Condition cond = MessageService.mineCondition(7L, false);

            assertFalse(cond.sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）：" + cond.sql());
            assertTrue(cond.sql().contains("user_id"),
                    "user_id 边界不受隔离开关影响：" + cond.sql());
        }
    }

    @Test
    void mineConditionShouldKeepUnreadFilterWhenOnlyUnread() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = MessageService.mineCondition(7L, true);

            assertTrue(cond.sql().contains("is_read"),
                    "onlyUnread=true 时未读过滤应保留：" + cond.sql());
            assertTrue(cond.sql().contains("tenant_id"),
                    "未读口径同样必须带租户过滤：" + cond.sql());
        }
    }
}
