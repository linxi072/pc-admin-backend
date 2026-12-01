package com.acme.scaffold.system.notifypref.service;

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
 * 通知偏好渠道总开关租户口径回归：fetchChannelMaster 为裸投影查询（dsl.select 直查
 * sys_user，租户隔离表），原条件无装饰——同一偏好过滤路径中偏好行走 SqlWriters.fetchList
 * （自动隔离）而总开关逃逸租户作用域，强隔离开启时两段读取口径分裂。现条件统一由
 * {@link NotificationPreferenceService#channelMasterCondition} 产出并自带租户装饰。
 */
class NotificationPreferenceTenantScopeTest {

    @Test
    void channelMasterConditionShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = NotificationPreferenceService.channelMasterCondition(
                    "notify_email", List.of(7L, 8L));

            assertTrue(cond.sql().contains("id"),
                    "id IN 边界应保留（按接收人批量取总开关）：" + cond.sql());
            assertTrue(cond.sql().contains("deleted"),
                    "未删除过滤应保留：" + cond.sql());
            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时总开关条件必须带租户过滤（裸投影查询）：" + cond.sql());
            assertTrue(cond.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42）：" + cond.binds());
        }
    }

    @Test
    void channelMasterConditionShouldNotFilterTenantWhenEnforcementOff() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(false);

            Condition cond = NotificationPreferenceService.channelMasterCondition(
                    "notify_email", List.of(7L));

            assertFalse(cond.sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）：" + cond.sql());
            assertTrue(cond.sql().contains("id"),
                    "id IN 边界不受隔离开关影响：" + cond.sql());
        }
    }
}
