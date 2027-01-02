package com.acme.scaffold.system.org.application;

import com.acme.scaffold.common.tenant.TenantContext;
import com.acme.scaffold.security.permission.DataScopeContext;
import com.acme.scaffold.security.permission.DataScopeResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class OrgScopeKeyTest {

    private final OrgService service = new OrgService(null);

    @AfterEach
    void cleanUp() {
        DataScopeContext.clear();
        TenantContext.clear();
    }

    @Test
    void cacheKeyShouldIncludeTenantScopeAndBypassMarker() {
        DataScopeContext.set(new DataScopeContext.Scope(7L, DataScopeResult.all()));
        String[] captured = new String[1];
        TenantContext.runWith(new TenantContext.TenantScope(1L, false), () -> {
            captured[0] = service.orgScopeKey();
            String bypass = TenantContext.runWithBypass(service::orgScopeKey);
            assertNotEquals(captured[0], bypass);
            assertEquals("BYPASS:ALL", bypass);
        });
        String key1 = captured[0];
        String[] captured2 = new String[1];
        TenantContext.runWith(new TenantContext.TenantScope(2L, false),
                () -> captured2[0] = service.orgScopeKey());
        String key2 = captured2[0];
        assertEquals("T1:ALL", key1);
        assertEquals("T2:ALL", key2);
        assertNotEquals(key1, key2);
    }

    @Test
    void cacheKeyShouldKeepDataScopeSignatureWithinTenant() {
        DataScopeContext.set(new DataScopeContext.Scope(7L, DataScopeResult.self()));
        TenantContext.setTenantId(3L);
        assertEquals("T3:SELF:7", service.orgScopeKey());
    }
}
