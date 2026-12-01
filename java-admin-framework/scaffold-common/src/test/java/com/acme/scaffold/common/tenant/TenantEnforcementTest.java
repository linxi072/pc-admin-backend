package com.acme.scaffold.common.tenant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 租户强制隔离裁决单测：无作用域时按默认租户收紧，不能静默放行全表访问。 */
class TenantEnforcementTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        TenantEnforcement.configure(null);
    }

    @Test
    void disabledEnforcementShouldNotFilterAndWritePlatformTenant() {
        TenantEnforcement.configure(props(false));

        assertFalse(TenantEnforcement.shouldEnforce("sys_user"));
        assertThrows(IllegalStateException.class, TenantEnforcement::currentTenantId);
    }

    @Test
    void enabledWithoutScopeShouldFallBackToDefaultTenant() {
        TenantEnforcement.configure(props(true));

        assertTrue(TenantEnforcement.shouldEnforce("sys_user"));
        assertEquals(7L, TenantEnforcement.currentTenantId());
    }

    @Test
    void explicitScopeShouldOverrideDefaultTenant() {
        TenantEnforcement.configure(props(true));
        TenantContext.setTenantId(42L);

        assertTrue(TenantEnforcement.shouldEnforce("sys_user"));
        assertEquals(42L, TenantEnforcement.currentTenantId());
    }

    @Test
    void platformTableShouldStayExemptWithoutScope() {
        TenantEnforcement.configure(props(true));

        assertFalse(TenantEnforcement.shouldEnforce("sys_menu"));
    }

    @Test
    void bypassScopeShouldStayExempt() {
        TenantEnforcement.configure(props(true));
        TenantContext.TenantScope bypass = new TenantContext.TenantScope(42L, true, true);

        TenantContext.runWith(bypass, () -> assertFalse(TenantEnforcement.shouldEnforce("sys_user")));
    }

    @Test
    void validateConfigurationShouldFailWhenSharedTableMissing() {
        TenantProperties props = props(true);
        // 漏掉 sys_dict_data：该表的查询与缓存键均按「无租户过滤」实现，缺失即口径漂移
        props.setPlatformTables(List.of("sys_tenant", "sys_menu", "sys_dict_type",
                "sys_config", "sys_api_resource"));
        TenantEnforcement.configure(props);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                TenantEnforcement::validateConfiguration);
        assertTrue(ex.getMessage().contains("sys_dict_data"),
                "缺失的共享维表应出现在错误提示中：" + ex.getMessage());
    }

    @Test
    void validateConfigurationShouldPassWithAllSharedTables() {
        TenantProperties props = props(true);
        props.setPlatformTables(List.of("sys_tenant", "sys_menu", "sys_dict_type",
                "sys_dict_data", "sys_config", "sys_api_resource"));
        TenantEnforcement.configure(props);

        TenantEnforcement.validateConfiguration();
    }

    @Test
    void validateConfigurationShouldPassWithUnknownTableNameButSharedTablesPresent() {
        // 拼写漂移（sys_dict_typ）不阻断启动，但共享维表基线必须齐全
        TenantProperties props = props(true);
        props.setPlatformTables(List.of("sys_tenant", "sys_menu", "sys_dict_type",
                "sys_dict_data", "sys_config", "sys_api_resource", "sys_dict_typ"));
        TenantEnforcement.configure(props);

        TenantEnforcement.validateConfiguration();
    }

    @Test
    void validateConfigurationShouldIgnoreWhenEnforcementDisabled() {
        TenantProperties props = props(false);
        props.setPlatformTables(List.of("sys_menu", "not_a_real_table"));
        TenantEnforcement.configure(props);

        // 隔离关闭时豁免列表不生效，配置漂移无实际影响，不做校验
        TenantEnforcement.validateConfiguration();
    }

    private static TenantProperties props(boolean enforce) {
        TenantProperties props = new TenantProperties();
        props.setEnabled(true);
        props.setEnforce(enforce);
        props.setDefaultTenantId(7L);
        props.setPlatformTables(List.of("sys_menu", "sys_dict_data"));
        return props;
    }
}
