package com.acme.scaffold.system.tenant.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 租户开通纯函数规则回归：角色/部门编码派生与管理员信息全额结构校验（写库前兜底）。 */
class TenantProvisioningRulesTest {

    @Test
    void derivedCodesShouldUppercaseTenantCode() {
        assertEquals("TENANT_ADMIN_ACME", TenantProvisioningRules.deriveRoleCode("acme"),
                "前缀 + 大写租户编码，避开角色码全局唯一冲突");
        assertEquals("TENANT_ADMIN_", TenantProvisioningRules.deriveRoleCode(null));
        assertEquals("DEPT_ACME", TenantProvisioningRules.deriveDeptCode("Acme"));
        assertEquals("DEPT_", TenantProvisioningRules.deriveDeptCode(null));
    }

    @Test
    void validateShouldPassWellFormedAdmin() {
        assertEquals(List.of(), TenantProvisioningRules.validate(
                "acme-admin", "Str0ng!Pass", "租户管理员", "13812348000", "admin@acme.example.com"));
        // 用户名空白回落默认 admin（不报错）
        assertEquals(List.of(), TenantProvisioningRules.validate(
                "  ", "Str0ng!Pass", "租户管理员", null, null));
    }

    @Test
    void validateShouldAggregateStructuralErrors() {
        List<String> errors = TenantProvisioningRules.validate("a", "short", "  ", "138-abc", "bad@@x");
        assertEquals(5, errors.size(), "五项结构错误并列聚合");
        assertEquals("管理员用户名长度须为 2–64 字符", errors.get(0));
        assertEquals("管理员显示名不能为空", errors.get(1));
        assertEquals("管理员初始密码至少 8 位", errors.get(2));
        assertEquals("管理员电话格式非法（仅含数字/空格/连字符/加号，5–20 位）", errors.get(3));
        assertEquals("管理员邮箱格式非法", errors.get(4));

        assertEquals(List.of("管理员用户名长度须为 2–64 字符"),
                TenantProvisioningRules.validate("x".repeat(65), "Str0ng!Pass", "名", null, null),
                "用户名超 64 位");
        assertEquals(List.of("管理员邮箱格式非法"),
                TenantProvisioningRules.validate(null, "Str0ng!Pass", "名", null, "zhou@example"),
                "null 用户名回落默认 admin，仅报邮箱错误");
    }

    @Test
    void validateShouldAppendPasswordPolicyErrorAfterStructure() {
        // 结构通过但密码过弱（≥8 位）：复杂度策略逐条拦截，首条失败即返回
        List<String> errors = TenantProvisioningRules.validate(
                "admin", "password", "租户管理员", null, null);
        assertEquals(List.of("密码必须包含大写字母"), errors);

        // 结构不通过时短路返回，不再触发密码复杂度校验
        List<String> shortCircuit = TenantProvisioningRules.validate(
                "a", "abc", "名", null, null);
        assertEquals(List.of("管理员用户名长度须为 2–64 字符", "管理员初始密码至少 8 位"),
                shortCircuit, "两项结构错误并列，无策略错误");
    }
}
