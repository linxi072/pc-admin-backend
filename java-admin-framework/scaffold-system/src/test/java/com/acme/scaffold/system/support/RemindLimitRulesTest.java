package com.acme.scaffold.system.support;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** 催办批量上限收敛共享规则回归：null 取默认、越界收敛而非报错（公告/站内信催办同源）。 */
class RemindLimitRulesTest {

    @Test
    void resolveRemindLimitShouldDefaultAndClamp() {
        assertEquals(100, RemindLimitRules.resolveRemindLimit(null), "未显式指定取默认");
        assertEquals(100, RemindLimitRules.resolveRemindLimit(100));
        assertEquals(1, RemindLimitRules.resolveRemindLimit(0), "越界收敛而非报错");
        assertEquals(1, RemindLimitRules.resolveRemindLimit(-5));
        assertEquals(500, RemindLimitRules.resolveRemindLimit(500), "上限恰为 MAX_REMIND_LIMIT");
        assertEquals(500, RemindLimitRules.resolveRemindLimit(5000));
    }
}
