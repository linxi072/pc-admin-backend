package com.acme.scaffold.common.tenant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 租户隔离态势快照组装回归：配置态/运行态/执行作用域/校验状态四类口径聚合。 */
class TenantIsolationRulesTest {

    @AfterEach
    void resetStaticState() {
        // 静态快照与线程作用域不得跨测试残留
        TenantEnforcement.configure(null);
        TenantContext.clear();
    }

    @Test
    void statusShouldBeDisabledWhenEnforcementOff() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(false);
        TenantEnforcement.configure(props);

        TenantIsolationStatusView view = TenantIsolationRules.buildStatus(props);
        assertTrue(view.isolationEnabled());
        assertFalse(view.enforceEnabled());
        assertTrue(view.configured());
        assertFalse(view.scopeSet());
        assertNull(view.currentTenantId());
        assertEquals(TenantIsolationRules.VALIDATION_DISABLED, view.validationStatus());
        assertTrue(view.validationMessage().contains("enforce=false"));
    }

    @Test
    void statusShouldBeOkWhenEnforcedWithValidConfig() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(true);
        props.setDefaultTenantId(0L);
        TenantEnforcement.configure(props);
        TenantContext.set(5L, false);

        TenantIsolationStatusView view = TenantIsolationRules.buildStatus(props);
        assertTrue(view.enforceEnabled());
        assertEquals(0L, view.defaultTenantId());
        assertEquals(List.of("sys_tenant", "sys_menu", "sys_dict_type", "sys_dict_data",
                "sys_config", "sys_api_resource"), view.platformTables());
        assertTrue(view.scopeSet());
        assertEquals(5L, view.currentTenantId());
        assertFalse(view.currentPlatformAdmin());
        assertFalse(view.currentBypass());
        assertEquals(TenantIsolationRules.VALIDATION_OK, view.validationStatus());
        assertTrue(view.validationMessage().contains("已生效"));
    }

    @Test
    void statusShouldReportPlatformAdminAndBypassScope() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(true);
        TenantEnforcement.configure(props);
        TenantContext.set(0L, true);

        TenantIsolationStatusView admin = TenantIsolationRules.buildStatus(props);
        assertTrue(admin.currentPlatformAdmin());
        assertFalse(admin.currentBypass());
        assertEquals(0L, admin.currentTenantId());

        // 旁路标记经 runWithBypass 生效（须先有作用域）
        TenantIsolationStatusView bypass = TenantContext.runWithBypass(
                () -> TenantIsolationRules.buildStatus(props));
        assertTrue(bypass.currentBypass());
        assertTrue(bypass.currentPlatformAdmin(), "旁路继承原作用域的平台管理员标记");
    }

    @Test
    void statusShouldBeInvalidWhenPlatformTablesEmpty() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(true);
        props.setPlatformTables(List.of());
        TenantEnforcement.configure(props);

        TenantIsolationStatusView view = TenantIsolationRules.buildStatus(props);
        assertEquals(TenantIsolationRules.VALIDATION_INVALID, view.validationStatus());
        assertTrue(view.validationMessage().contains("platform-tables 为空"),
                "INVALID 说明须含可操作修正建议");
        assertTrue(view.enforceEnabled());
    }

    @Test
    void statusShouldBeDisabledWhenConfigSnapshotMissing() {
        TenantEnforcement.configure(null);
        TenantProperties props = new TenantProperties();
        props.setEnforce(false);

        TenantIsolationStatusView view = TenantIsolationRules.buildStatus(props);
        assertFalse(view.enforceEnabled());
        assertFalse(view.configured());
        assertEquals(TenantIsolationRules.VALIDATION_DISABLED, view.validationStatus());
    }
}
