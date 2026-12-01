package com.acme.scaffold.system.announcement.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.mybatis.dsl.Condition;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 公告已读回执阅读人关键字子查询回归：原实现为裸 select 直查 sys_user——
 * 无未删除过滤（已删除用户命中关键字）、无租户装饰（强隔离开启时子查询逃逸
 * 租户作用域，与主分页 SqlWriters.page 自动隔离口径分裂）、LIKE 通配符未转义
 * （R59 全仓收敛漏网点）。与 MessageReadService.readerKeywordCondition 同构，
 * 统一由 readerKeywordCondition 产出：notDeleted + withTenant + likePattern/ESCAPE。
 */
class AnnouncementReceiptKeywordConditionTest {

    @Test
    void keywordConditionShouldScopeToCurrentTenantWhenEnforced() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(true);
            enforcement.when(TenantEnforcement::currentTenantId).thenReturn(42L);

            Condition cond = AnnouncementReadService.readerKeywordCondition("张三");

            assertTrue(cond.sql().contains("deleted"),
                    "未删除过滤应保留（已删除用户不得命中关键字）：" + cond.sql());
            assertTrue(cond.sql().contains("display_name") && cond.sql().contains("username"),
                    "display_name/username 双列匹配应保留：" + cond.sql());
            assertTrue(cond.sql().contains("tenant_id"),
                    "强隔离开启时关键字子查询必须带租户过滤（裸 select 直查 sys_user）：" + cond.sql());
            assertTrue(cond.binds().contains(42L),
                    "租户过滤应绑定当前租户 ID（42）：" + cond.binds());
        }
    }

    @Test
    void keywordConditionShouldNotFilterTenantWhenEnforcementOff() {
        try (MockedStatic<TenantEnforcement> enforcement = mockStatic(TenantEnforcement.class)) {
            enforcement.when(() -> TenantEnforcement.shouldEnforce(anyString())).thenReturn(false);

            Condition cond = AnnouncementReadService.readerKeywordCondition("张三");

            assertFalse(cond.sql().contains("tenant_id"),
                    "隔离关闭时不追加租户条件（单租户部署保持既有行为）：" + cond.sql());
            assertTrue(cond.sql().contains("deleted"),
                    "未删除过滤不受隔离开关影响：" + cond.sql());
        }
    }

    @Test
    void keywordShouldEscapeLikeWildcards() {
        Condition cond = AnnouncementReadService.readerKeywordCondition("a%b_c");

        assertTrue(cond.sql().contains("ESCAPE '\\'"),
                "LIKE 应带 ESCAPE 子句：" + cond.sql());
        assertTrue(cond.binds().contains("%a\\%b\\_c%"),
                "关键字中的 % / _ 应转义后再拼 LIKE 模式：" + cond.binds());
    }
}
