package com.acme.scaffold.system.notifylog.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.mybatis.dsl.Condition;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 通知发送记录查询租户口径与关键字转义回归：summary 走裸 DSL 聚合（selectCount / max），
 * 不经 SqlWriters 的 withTenant 自动隔离——筛选条件必须自带租户过滤，否则强隔离开启时
 * 统计摘要跨租户泄露且与分页列表（自动隔离）口径漂移；关键字 LIKE 需转义通配符。
 */
class NotificationRecordConditionTest {

    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 1, 23, 59, 59);

    @Test
    void buildConditionShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = NotificationRecordService.buildCondition(null, null, null, FROM, TO);

            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时筛选条件必须带租户过滤（summary 为裸聚合查询）：" + cond.sql());
            assertTrue(cond.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42）：" + cond.binds());
            assertTrue(cond.sql().contains("sent_at"), "时间窗过滤应保留：" + cond.sql());
        }
    }

    @Test
    void buildConditionShouldNotFilterTenantWhenEnforcementOff() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(false);

            Condition cond = NotificationRecordService.buildCondition(null, null, null, FROM, TO);

            assertFalse(cond.sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）：" + cond.sql());
        }
    }

    @Test
    void keywordShouldEscapeLikeWildcards() {
        Condition cond = NotificationRecordService.buildCondition(
                null, null, "a%b_c", null, null);

        assertTrue(cond.sql().contains("ESCAPE '\\'"),
                "LIKE 应带 ESCAPE 子句：" + cond.sql());
        assertTrue(cond.binds().contains("%a\\%b\\_c%"),
                "关键字中的 % / _ 应转义后再拼 LIKE 模式：" + cond.binds());
    }
}
