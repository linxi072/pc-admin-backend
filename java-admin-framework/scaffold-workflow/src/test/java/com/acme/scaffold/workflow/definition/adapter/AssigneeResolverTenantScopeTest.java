package com.acme.scaffold.workflow.definition.adapter;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.mybatis.dsl.Condition;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 审批受让人解析租户口径回归：resolve 全链路原为裸 select 直查租户隔离表
 * （sys_role/sys_org/sys_user/sys_user_role/sys_user_org）且无装饰——强隔离开启时
 * 租户 A 的流程可按相同 role_code/org_id/用户 ID 解析到租户 B 的审批人（跨租户
 * 受让人泄露）。现统一由 roleByCodeCondition / orgExistsCondition /
 * activeUserCondition 及各查询点的 withTenant 装饰修复。
 */
class AssigneeResolverTenantScopeTest {

    @Test
    void roleByCodeConditionShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = AssigneeResolver.roleByCodeCondition("MANAGER");

            assertTrue(cond.sql().contains("role_code"),
                    "role_code 匹配应保留：" + cond.sql());
            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时角色解析必须带租户过滤（sys_role 为租户隔离表）：" + cond.sql());
            assertTrue(cond.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42）：" + cond.binds());
        }
    }

    @Test
    void orgExistsConditionShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = AssigneeResolver.orgExistsCondition(9L);

            assertTrue(cond.sql().contains("id"),
                    "部门 id 存在性校验应保留：" + cond.sql());
            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时部门解析必须带租户过滤（sys_org 为租户隔离表）：" + cond.sql());
            assertTrue(cond.binds().contains(9L),
                    "部门 id 绑定应保留：" + cond.binds());
        }
    }

    @Test
    void activeUserConditionShouldKeepDeletedFilterAndAddTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = AssigneeResolver.activeUserCondition();

            assertTrue(cond.sql().contains("deleted"),
                    "未删除过滤应保留（已注销账号不得成为审批人）：" + cond.sql());
            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时活跃用户子查询必须带租户过滤（sys_user 为租户隔离表）：" + cond.sql());
            assertTrue(cond.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42）：" + cond.binds());
        }
    }

    @Test
    void conditionsShouldNotFilterTenantWhenEnforcementOff() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(false);

            assertFalse(AssigneeResolver.roleByCodeCondition("MANAGER").sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）");
            assertFalse(AssigneeResolver.orgExistsCondition(9L).sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）");
            assertFalse(AssigneeResolver.activeUserCondition().sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（未删除过滤不受开关影响）");
        }
    }
}
