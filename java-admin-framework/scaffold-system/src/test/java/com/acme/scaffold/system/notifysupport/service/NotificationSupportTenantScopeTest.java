package com.acme.scaffold.system.notifysupport.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.mybatis.dsl.Condition;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 通知地址反查租户口径回归：fetchUserIdsByAddress 为裸投影查询（dsl.select 直查
 * sys_user，租户隔离表），原条件无装饰——强隔离开启时逃逸租户作用域，与同一派发链路
 * 中偏好行/免打扰的自动隔离口径分裂。现条件统一由
 * {@link NotificationSupport#addressUserCondition} 产出并自带租户装饰
 * （偏好过滤与免打扰过滤、M15 退订链接注入共用此入口）。
 */
class NotificationSupportTenantScopeTest {

    @Test
    void addressUserConditionShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = NotificationSupport.addressUserCondition(
                    "email", List.of("a@example.com"));

            assertTrue(cond.sql().contains("email"),
                    "email IN 边界应保留：" + cond.sql());
            assertTrue(cond.sql().contains("deleted"),
                    "未删除过滤应保留：" + cond.sql());
            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时地址反查条件必须带租户过滤（裸投影查询）：" + cond.sql());
            assertTrue(cond.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42）：" + cond.binds());
        }
    }

    @Test
    void addressUserConditionShouldNotFilterTenantWhenEnforcementOff() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(false);

            Condition cond = NotificationSupport.addressUserCondition(
                    "mobile", List.of("13800000000"));

            assertFalse(cond.sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）：" + cond.sql());
            assertTrue(cond.binds().contains("13800000000"),
                    "地址绑定应保留（mobile 原样）：" + cond.binds());
        }
    }
}
