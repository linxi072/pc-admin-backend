package com.acme.scaffold.security.permission;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.acme.scaffold.common.sensitive.SensitiveType;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 字段级数据权限纯函数回归：权限码派生/解析、展示名回退、字段合并去重与注解结构校验。 */
class ColumnPermissionRulesTest {

    // ------------------------------------------------------------------
    // 权限码派生与解析
    // ------------------------------------------------------------------

    @Test
    void columnPermissionCodeShouldComposeResourceAndField() {
        assertEquals("system:user:column:mobile",
                ColumnPermissionRules.columnPermissionCode("system:user", "mobile"));
    }

    @Test
    void parseCodeShouldRejectMalformedCodes() {
        assertEquals(new ColumnPermissionRules.ColumnCode("system:user", "mobile"),
                ColumnPermissionRules.parseCode("system:user:column:mobile"));
        assertNull(ColumnPermissionRules.parseCode(null));
        assertNull(ColumnPermissionRules.parseCode("  "));
        assertNull(ColumnPermissionRules.parseCode("system:user.mobile"), "缺分隔符");
        assertNull(ColumnPermissionRules.parseCode(":column:mobile"), "资源段为空");
        assertNull(ColumnPermissionRules.parseCode("system:user:column:"), "字段段为空");
        assertNull(ColumnPermissionRules.parseCode("system:user:column:  "), "字段段纯空白");
    }

    // ------------------------------------------------------------------
    // 展示名回退
    // ------------------------------------------------------------------

    @Test
    void resolveNameShouldFallBackToResourceCode() {
        assertEquals("用户管理", ColumnPermissionRules.resolveName("system:user", "用户管理"));
        assertEquals("system:user", ColumnPermissionRules.resolveName("system:user", ""));
        assertEquals("system:user", ColumnPermissionRules.resolveName("system:user", null));
        assertEquals("mobile", ColumnPermissionRules.resolveFieldLabel("mobile", "  "));
        assertEquals("手机号", ColumnPermissionRules.resolveFieldLabel("mobile", "手机号"));
    }

    // ------------------------------------------------------------------
    // 字段合并
    // ------------------------------------------------------------------

    @Test
    void mergeFieldsShouldDedupKeepFirstAndApplyDefaults() {
        ColumnField first = new ColumnField() {
            @Override public String name() { return "mobile"; }
            @Override public String label() { return "手机号"; }
            @Override public ColumnStrategy strategy() { return ColumnStrategy.HIDE; }
            @Override public SensitiveType sensitiveType() { return SensitiveType.MOBILE; }
            @Override public Class<ColumnField> annotationType() { return ColumnField.class; }
        };
        ColumnField second = new ColumnField() {
            @Override public String name() { return "mobile"; }
            @Override public String label() { return "重复声明"; }
            @Override public ColumnStrategy strategy() { return ColumnStrategy.MASK; }
            @Override public SensitiveType sensitiveType() { return SensitiveType.NONE; }
            @Override public Class<ColumnField> annotationType() { return ColumnField.class; }
        };
        ColumnField noLabel = new ColumnField() {
            @Override public String name() { return "id_card"; }
            @Override public String label() { return ""; }
            @Override public ColumnStrategy strategy() { return null; }
            @Override public SensitiveType sensitiveType() { return SensitiveType.NONE; }
            @Override public Class<ColumnField> annotationType() { return ColumnField.class; }
        };

        List<ColumnPermissionFieldView> out = ColumnPermissionRules.mergeFields(
                List.of(first, second, noLabel));
        assertEquals(2, out.size(), "重复字段保留首次声明");
        assertEquals(new ColumnPermissionFieldView("mobile", "手机号",
                ColumnStrategy.HIDE, SensitiveType.MOBILE), out.get(0));
        assertEquals(new ColumnPermissionFieldView("id_card", "id_card",
                ColumnStrategy.MASK, SensitiveType.NONE), out.get(1), "label 回退字段名、strategy 回退 MASK");
    }

    // ------------------------------------------------------------------
    // 注解结构校验
    // ------------------------------------------------------------------

    private static ColumnPermission ann(String resourceCode, ColumnField... fields) {
        return new ColumnPermission() {
            @Override public String resourceCode() { return resourceCode; }
            @Override public String name() { return ""; }
            @Override public ColumnField[] fields() { return fields; }
            @Override public Class<ColumnPermission> annotationType() { return ColumnPermission.class; }
        };
    }

    private static ColumnField field(String name) {
        return new ColumnField() {
            @Override public String name() { return name; }
            @Override public String label() { return ""; }
            @Override public ColumnStrategy strategy() { return ColumnStrategy.MASK; }
            @Override public SensitiveType sensitiveType() { return SensitiveType.NONE; }
            @Override public Class<ColumnField> annotationType() { return ColumnField.class; }
        };
    }

    @Test
    void validateShouldReportStructuralProblems() {
        assertEquals(List.of("注解声明为空"), ColumnPermissionRules.validate(null));
        assertEquals(List.of("resourceCode 必填"),
                ColumnPermissionRules.validate(ann(" ", field("mobile"))));
        assertEquals(List.of("fields 至少声明一个受控字段"),
                ColumnPermissionRules.validate(ann("system:user")));
        assertEquals(List.of("存在字段名为空的受控字段"),
                ColumnPermissionRules.validate(ann("system:user", field(" "))));
        List<String> errors = ColumnPermissionRules.validate(
                ann("system:user", field("mobile"), field("mobile")));
        assertEquals(List.of("受控字段名重复: mobile"), errors);
    }

    @Test
    void validateShouldPassWellFormedDeclaration() {
        assertEquals(List.of(), ColumnPermissionRules.validate(
                ann("system:user", field("mobile"), field("id_card"))));
    }
}
