package com.acme.scaffold.config.multiregion;

import com.acme.scaffold.common.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 多区域路由切换租户时保留平台管理员/旁路标记并还原作用域的回归。 */
class MultiRegionRouterTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        com.acme.scaffold.config.datasource.DataSourceContextHolder.clear();
    }

    @Test
    void preservesPlatformAdminAndBypassWhileRouting() {
        MultiRegionRouter router = new MultiRegionRouter(
                TenantUnitMapping.create("primary", java.util.Map.of(7L, "unit7"), java.util.List.of()));
        TenantContext.set(new TenantContext.TenantScope(1L, true, true));

        router.runWithTenant(7L, () -> {
            assertEquals(7L, TenantContext.requireTenantId());
            assertTrue(TenantContext.isPlatformAdmin(), "平台管理员标记不得因切换租户丢失");
            assertTrue(TenantContext.isBypass(), "跨租户旁路标记不得因切换租户丢失");
            assertEquals("unit7", com.acme.scaffold.config.datasource.DataSourceContextHolder.get());
        });

        assertEquals(1L, TenantContext.requireTenantId());
        assertTrue(TenantContext.isPlatformAdmin());
        assertTrue(TenantContext.isBypass());
        assertNull(com.acme.scaffold.config.datasource.DataSourceContextHolder.get());
    }
}
