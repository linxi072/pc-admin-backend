package com.acme.scaffold.common.tenant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 租户纯函数规则回归：ID 解析/归一、编码/名称结构校验与全字段错误聚合。 */
class TenantRulesTest {

    // ------------------------------------------------------------------
    // 租户 ID
    // ------------------------------------------------------------------

    @Test
    void tenantIdValidationShouldTreatZeroAsPlatformTenant() {
        assertTrue(TenantRules.isValidTenantId(0L));
        assertTrue(TenantRules.isValidTenantId(7L));
        assertFalse(TenantRules.isValidTenantId(null));
        assertFalse(TenantRules.isValidTenantId(-1L));
        assertTrue(TenantRules.isPlatformTenant(0L));
        assertFalse(TenantRules.isPlatformTenant(null));
        assertFalse(TenantRules.isPlatformTenant(7L));
    }

    @Test
    void normalizeTenantIdShouldAcceptNumberAndNumericStringOnly() {
        assertEquals(7L, TenantRules.normalizeTenantId(7L));
        assertEquals(7L, TenantRules.normalizeTenantId(7));
        assertEquals(12L, TenantRules.normalizeTenantId(" 12 "));
        assertEquals(0L, TenantRules.normalizeTenantId("0"));
        assertNull(TenantRules.normalizeTenantId(null));
        assertNull(TenantRules.normalizeTenantId(-3L), "负数不静默回落");
        assertNull(TenantRules.normalizeTenantId(""));
        assertNull(TenantRules.normalizeTenantId("abc"));
        assertNull(TenantRules.normalizeTenantId("-3"), "负数字符串拒绝");
    }

    // ------------------------------------------------------------------
    // 编码/名称结构
    // ------------------------------------------------------------------

    @Test
    void tenantCodeShouldRequireUppercase3To64() {
        assertTrue(TenantRules.isValidTenantCode("ACME"));
        assertTrue(TenantRules.isValidTenantCode("ABC"), "下限 3 位");
        assertTrue(TenantRules.isValidTenantCode("A".repeat(64)), "上限 64 位");
        assertTrue(TenantRules.isValidTenantCode("ACME-01_X"));
        assertFalse(TenantRules.isValidTenantCode(null));
        assertFalse(TenantRules.isValidTenantCode("ab"), "低于 3 位");
        assertFalse(TenantRules.isValidTenantCode("A".repeat(65)), "超过 64 位");
        assertFalse(TenantRules.isValidTenantCode("acme"), "小写拒绝");
        assertFalse(TenantRules.isValidTenantCode("AC ME"), "空格非法");
    }

    @Test
    void tenantNameShouldBeTrimmed1To128() {
        assertTrue(TenantRules.isValidTenantName(" 租户A "));
        assertTrue(TenantRules.isValidTenantName("名".repeat(128)));
        assertFalse(TenantRules.isValidTenantName(null));
        assertFalse(TenantRules.isValidTenantName("   "));
        assertFalse(TenantRules.isValidTenantName("名".repeat(129)));
    }

    // ------------------------------------------------------------------
    // 全字段校验
    // ------------------------------------------------------------------

    @Test
    void validateTenantShouldAggregateAllStructuralErrors() {
        assertEquals(List.of(), TenantRules.validateTenant("ACME", "Acme 租户"));

        List<String> errors = TenantRules.validateTenant("ac", "  ");
        assertEquals(2, errors.size(), "编码与名称错误并列聚合");
        assertEquals("租户编码须为 3–64 位大写字母/数字/下划线/连字符", errors.get(0));
        assertEquals("租户名称须为 1–128 字符", errors.get(1));
    }

    @Test
    void validateTenantShouldGuardStatusAndContactsAndExpire() {
        // 状态归一大小写不敏感；空白视作未提供不报错
        assertEquals(List.of(), TenantRules.validateTenant("ACME", "租户", "enabled", null, null, null));
        assertEquals(List.of(), TenantRules.validateTenant("ACME", "租户", "  ", null, null, null));
        assertEquals(List.of("租户状态非法（须为 ENABLED/DISABLED）"),
                TenantRules.validateTenant("ACME", "租户", "FROZEN", null, null, null));

        // 联系人：空视为未填；非空须匹配
        assertEquals(List.of(), TenantRules.validateTenant("ACME", "租户", null,
                "13812348000", "zhou@example.com", null));
        assertEquals(List.of("联系人电话格式非法（仅含数字/空格/连字符/加号，5–20 位）"),
                TenantRules.validateTenant("ACME", "租户", null,
                        "138-abc", null, null));
        assertEquals(List.of("联系人邮箱格式非法"),
                TenantRules.validateTenant("ACME", "租户", null,
                        null, "zhou@example", null));

        // 过期时间：须晚于当前时刻
        assertEquals(List.of("过期时间须晚于当前时刻"),
                TenantRules.validateTenant("ACME", "租户", null, null, null,
                        LocalDateTime.now().minusMinutes(1)));
        assertEquals(List.of(), TenantRules.validateTenant("ACME", "租户", null, null, null,
                LocalDateTime.now().plusDays(30)));

        // 多项错误聚合
        List<String> multi = TenantRules.validateTenant("ACME", "租户", "FROZEN",
                "138-abc", "zhou@example", LocalDateTime.now().minusMinutes(1));
        assertEquals(List.of("租户状态非法（须为 ENABLED/DISABLED）",
                "联系人电话格式非法（仅含数字/空格/连字符/加号，5–20 位）",
                "联系人邮箱格式非法",
                "过期时间须晚于当前时刻"), multi);
    }

    @Test
    void contactValidatorsShouldTreatBlankAsUnfilled() {
        assertTrue(TenantRules.isValidContactPhone(null));
        assertTrue(TenantRules.isValidContactPhone("  "));
        assertTrue(TenantRules.isValidContactPhone("+86 138-1234-8000"));
        assertFalse(TenantRules.isValidContactPhone("123"), "少于 5 位");
        assertFalse(TenantRules.isValidContactPhone("1381234800012345678901"), "超过 20 位");
        assertTrue(TenantRules.isValidContactEmail("zhou@test.example.cn"));
        assertFalse(TenantRules.isValidContactEmail("zhou@example"));
        assertEquals("ENABLED", TenantRules.normalizeTenantStatus("Enabled"));
        assertNull(TenantRules.normalizeTenantStatus("FROZEN"));
        assertTrue(TenantRules.isValidContactName(" 张三 "));
        assertFalse(TenantRules.isValidContactName("  "));
    }
}
