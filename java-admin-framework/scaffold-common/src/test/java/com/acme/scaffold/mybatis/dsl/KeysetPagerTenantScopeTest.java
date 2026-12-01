package com.acme.scaffold.mybatis.dsl;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.acme.scaffold.common.tenant.TenantContext;
import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.common.tenant.TenantProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * KeysetPager 租户隔离装饰回归：keyset 分页为直连 DSL 读取入口（不经 SqlWriters 的
 * 自动隔离），此前用户/消息/登录日志/文件/审计日志 6 处 keyset 分页均无租户过滤，
 * 强隔离开启时跨租户泄露。入口统一经 tenantScoped 装饰（与 SqlWriters.scopedSelect
 * 同口径），enforce 关闭或旁路时零回归。
 */
class KeysetPagerTenantScopeTest {

    @AfterEach
    void tearDown() {
        TenantEnforcement.configure(null);
        TenantContext.clear();
    }

    @Test
    void tenantScopedShouldAppendTenantFilterWhenEnforced() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(true);
        TenantEnforcement.configure(props);
        TenantContext.runWith(new TenantContext.TenantScope(42L, false, false), () -> {
            Condition cond = DSL.trueCondition();
            Condition scoped = KeysetPager.tenantScoped(SqlTables.SYS_LOGIN_LOG, cond);
            assertTrue(scoped.sql().contains("tenant_id"),
                    "强隔离开启时 keyset 分页条件必须带租户过滤：" + scoped.sql());
            assertTrue(scoped.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42）：" + scoped.binds());
        });
    }

    @Test
    void tenantScopedShouldReturnOriginalConditionWhenEnforcementOff() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(false);
        TenantEnforcement.configure(props);

        Condition cond = DSL.trueCondition();
        Condition scoped = KeysetPager.tenantScoped(SqlTables.SYS_LOGIN_LOG, cond);
        assertFalse(scoped.sql().contains("tenant_id"),
                "隔离关闭时不追加租户条件（单租户部署零回归）：" + scoped.sql());
    }

    @Test
    void tenantScopedShouldReturnOriginalConditionUnderBypass() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(true);
        TenantEnforcement.configure(props);
        TenantContext.runWith(new TenantContext.TenantScope(0L, true, true), () -> {
            Condition cond = DSL.trueCondition();
            Condition scoped = KeysetPager.tenantScoped(SqlTables.SYS_LOGIN_LOG, cond);
            assertFalse(scoped.sql().contains("tenant_id"),
                    "跨租户旁路下不追加租户条件：" + scoped.sql());
        });
    }

    @Test
    void tenantScopedShouldNotTouchTableWithoutTenantColumn() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(true);
        TenantEnforcement.configure(props);
        TenantContext.runWith(new TenantContext.TenantScope(42L, false, false), () -> {
            // 平台维表（sys_menu 等）不在隔离范围，条件应原样返回
            SqlTables.TableRef table = mock(SqlTables.TableRef.class);
            org.mockito.Mockito.when(table.name()).thenReturn("sys_menu");
            org.mockito.Mockito.when(table.has("tenant_id")).thenReturn(false);
            Condition cond = DSL.trueCondition();
            Condition scoped = KeysetPager.tenantScoped(table, cond);
            assertFalse(scoped.sql().contains("tenant_id"),
                    "无 tenant_id 列的平台维表不应追加租户条件：" + scoped.sql());
        });
    }
}
