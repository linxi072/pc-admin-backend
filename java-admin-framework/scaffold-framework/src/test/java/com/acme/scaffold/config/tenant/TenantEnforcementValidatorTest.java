package com.acme.scaffold.config.tenant;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.common.tenant.TenantProperties;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 多租户强制隔离启动护栏回归：fail-fast 中止带病上线与默认零回归放行。 */
class TenantEnforcementValidatorTest {

    @AfterEach
    void resetStaticState() {
        TenantEnforcement.configure(null);
    }

    @Test
    void defaultConfigShouldPassThroughWithoutBlocking() {
        TenantEnforcement.configure(null);
        TenantProperties props = new TenantProperties();
        new TenantEnforcementValidator(props).run();
        // 防御：run 时快照未注入则先注入
        assertTrue(TenantEnforcement.isConfigured(), "run 后快照已注入");
        assertFalse(TenantEnforcement.isEnabled(), "默认 enforce=false，启动零回归放行");
    }

    @Test
    void validEnforcedConfigShouldPass() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(true);
        TenantEnforcement.configure(props);
        assertDoesNotThrow(() -> new TenantEnforcementValidator(props).run());
        assertTrue(TenantEnforcement.isEnabled());
    }

    @Test
    void invalidEnforcedConfigShouldFailFast() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(true);
        props.setPlatformTables(List.of());
        TenantEnforcement.configure(props);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new TenantEnforcementValidator(props).run(),
                "配置不全却开启强制隔离须中止启动（阻止平台维表不可见/数据越权上线）");
        assertTrue(ex.getMessage().startsWith("多租户强制隔离配置校验失败，应用启动中止："),
                "校验信息随异常一并抛出");
        assertTrue(ex.getMessage().contains("platform-tables 为空"));
    }
}
