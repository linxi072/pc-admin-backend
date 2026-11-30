package com.acme.scaffold.system.config.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** 系统参数分组规则回归：命名空间前缀派生、分组展示名与不可变视图（M36）。 */
class ConfigGroupRulesTest {

    @Test
    void deriveGroupShouldTakeNamespacePrefix() {
        assertEquals("security", ConfigGroupRules.deriveGroup("security.jwt.issuer"));
        assertEquals("notification", ConfigGroupRules.deriveGroup("notification.wecom.enabled"));
        assertEquals("other", ConfigGroupRules.deriveGroup("plainKey"), "无前缀归入 other");
        assertEquals("other", ConfigGroupRules.deriveGroup(""));
        assertEquals("other", ConfigGroupRules.deriveGroup("   "));
        assertEquals("other", ConfigGroupRules.deriveGroup(null));
    }

    @Test
    void groupLabelShouldFallbackForUnknownGroup() {
        assertEquals("安全", ConfigGroupRules.groupLabel("security"));
        assertEquals("通知", ConfigGroupRules.groupLabel("notification"));
        assertEquals("导入导出", ConfigGroupRules.groupLabel("export"));
        assertEquals("导入导出", ConfigGroupRules.groupLabel("import"), "import/export 同组展示");
        assertEquals("限流", ConfigGroupRules.groupLabel("ratelimit"));
        assertEquals("custom", ConfigGroupRules.groupLabel("custom"), "未知分组回退为前缀本体");
        assertEquals("other", ConfigGroupRules.groupLabel(null), "null 回退为 other 占位");
    }

    @Test
    void groupLabelsShouldBeImmutableView() {
        assertThrows(UnsupportedOperationException.class,
                () -> ConfigGroupRules.groupLabels().put("new", "新分组"),
                "导出视图不可变，防调用方污染分组字典");
        assertEquals(11, ConfigGroupRules.groupLabels().size(), "已知分组 11 个");
    }
}
