package com.acme.scaffold.common.tenant;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 租户解析回归：请求头仅平台管理员可覆盖，普通用户不能伪造 X-Tenant-Id 越权。 */
class TenantResolverTest {

    @Test
    void nonPlatformUserCannotOverrideTenantByHeader() {
        TenantProperties props = new TenantProperties();
        assertEquals(7L, TenantResolver.resolveTenantId("99", Map.of("tid", 7), props, false));
        // 旧重载同样不允许未鉴权的请求头覆盖
        assertEquals(7L, TenantResolver.resolveTenantId("99", Map.of("tid", 7), props));
    }

    @Test
    void platformAdminCanOverrideTenantByHeader() {
        TenantProperties props = new TenantProperties();
        assertEquals(99L, TenantResolver.resolveTenantId("99", Map.of("tid", 7), props, true));
        assertTrue(TenantResolver.isPlatformAdmin(Set.of("PLATFORM_ADMIN"), props));
        assertFalse(TenantResolver.isPlatformAdmin(Set.of("USER"), props));
        assertFalse(TenantResolver.isPlatformAdmin(null, props));
    }

    @Test
    void invalidHeaderFallsBackToClaimAndDisabledUsesDefaultTenant() {
        TenantProperties props = new TenantProperties();
        props.setDefaultTenantId(0L);
        assertEquals(7L, TenantResolver.resolveTenantId("-1", Map.of("tid", "7"), props, true));
        assertEquals(99L, TenantResolver.resolveTenantId("99", Map.of("tid", 7), props, true));
        props.setEnabled(false);
        assertEquals(0L, TenantResolver.resolveTenantId("99", Map.of("tid", 7), props, true));
    }
}
