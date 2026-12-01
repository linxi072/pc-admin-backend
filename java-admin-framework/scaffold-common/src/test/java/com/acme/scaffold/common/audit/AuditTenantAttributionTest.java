package com.acme.scaffold.common.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.tenant.TenantContext;
import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.common.tenant.TenantProperties;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 审计租户归属回归：审计落库在 auditExecutor 线程执行（无租户上下文），历史实现
 * 硬编码 tenant_id=0——租户管理员的操作留痕全部归属平台租户，租户作用域查询
 * （SqlWriters 自动装饰）看不到自己的审计。现于捕获侧（调用方线程）定格租户：
 * 已设置 TenantContext 取当前作用域；未设置但 enforce 开启收紧到默认租户（与读
 * 路径无作用域语义一致）；其余记 null，落库回落平台租户 0（旧行为兼容）。
 */
class AuditTenantAttributionTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        TenantEnforcement.configure(null);
    }

    @Test
    void buildShouldCaptureCurrentTenantScope() {
        AuditAspect aspect = aspect();
        TenantContext.set(42L, false);

        AuditRecord record = aspect.build("system", "OPERATION", "演示", "1.2.3.4", "t1",
                "GET", "/api/x", null, null, "0", true, 5L);

        assertEquals(42L, record.getTenantId(), "审计记录应在捕获侧定格当前租户作用域");
    }

    @Test
    void buildShouldFallBackToDefaultTenantWhenEnforcedWithoutScope() {
        AuditAspect aspect = aspect();
        TenantProperties props = new TenantProperties();
        props.setEnforce(true);
        props.setDefaultTenantId(7L);
        TenantEnforcement.configure(props);

        AuditRecord record = aspect.build("system", "OPERATION", "演示", "1.2.3.4", "t1",
                "GET", "/api/x", null, null, "0", true, 5L);

        assertEquals(7L, record.getTenantId(),
                "enforce 开启且无作用域时应收紧到配置默认租户（与读路径语义一致）");
    }

    @Test
    void buildShouldLeaveTenantNullWhenNoContextAndEnforcementOff() {
        AuditAspect aspect = aspect();
        TenantContext.clear();
        TenantEnforcement.configure(null);

        AuditRecord record = aspect.build("system", "OPERATION", "演示", "1.2.3.4", "t1",
                "GET", "/api/x", null, null, "0", true, 5L);

        assertNull(record.getTenantId(), "隔离未开启且无作用域时不虚构租户归属");
    }

    @Test
    void toEntityShouldMapCapturedTenantAndFallBackToPlatformTenant() {
        AuditLogService service = service();

        AuditRecord scoped = AuditRecord.of("system", "OPERATION", "演示").tenant(42L);
        assertEquals(42L, service.toEntity(scoped).getTenantId(),
                "捕获侧租户应映射到落库实体");

        AuditRecord systemLevel = AuditRecord.of("system", "OPERATION", "演示");
        assertEquals(0L, service.toEntity(systemLevel).getTenantId(),
                "无租户上下文的系统级操作回落平台租户（旧行为兼容）");
    }

    @Test
    void toEntityShouldPreserveAuditColumns() {
        AuditLogService service = service();
        AuditRecord record = AuditRecord.of("system", "OPERATION", "演示")
                .operator(9L, "alice")
                .tenant(42L);

        var entity = service.toEntity(record);

        assertEquals("system", entity.getModuleCode());
        assertEquals(9L, entity.getOperatorId());
        assertEquals(42L, entity.getTenantId());
        assertEquals(SqlTables.SYS_OPERATION_LOG.name(), "sys_operation_log");
    }

    private static AuditAspect aspect() {
        SecurityContextFacade security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.empty());
        return new AuditAspect(security, service(), new ObjectMapper(),
                mock(com.acme.scaffold.common.web.ClientIpResolver.class));
    }

    private static AuditLogService service() {
        Executor direct = Runnable::run;
        return new AuditLogService(mock(com.acme.scaffold.mybatis.dsl.DSLContext.class),
                direct, new ObjectMapper());
    }
}
