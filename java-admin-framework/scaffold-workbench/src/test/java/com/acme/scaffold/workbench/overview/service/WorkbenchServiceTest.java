package com.acme.scaffold.workbench.overview.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.workbench.overview.domain.StatCardView;
import com.acme.scaffold.workbench.overview.domain.WorkbenchStatsView;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 工作台统计聚合回归：周期型卡片（今日 vs 昨日真实趋势与环比）与快照型卡片
 * （无历史基线趋势恒持平，不伪造涨跌）、未登录视角「我的待办」为零、
 * 聚合走 count 不加载明细实体的口径。
 */
class WorkbenchServiceTest {

    @Test
    void statsShouldAssemblePeriodicAndSnapshotCards() {
        DSLContext dsl = mock(DSLContext.class);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            // 调用顺序：新增用户今日/昨日 → 发起流程今日/昨日 → 我的待办 → 运行中流程 → 在线接口
            when(SqlWriters.count(eq(dsl), eq(SqlTables.SYS_USER), any())).thenReturn(3L, 5L);
            when(SqlWriters.count(eq(dsl), eq(SqlTables.WF_INSTANCE_EXT), any())).thenReturn(2L, 0L, 11L);
            when(SqlWriters.count(eq(dsl), eq(SqlTables.SYS_API_RESOURCE), any())).thenReturn(13L);
            when(SqlWriters.count(eq(dsl), eq(SqlTables.WF_TASK_EXT), any())).thenReturn(7L);

            WorkbenchStatsView view = new WorkbenchService(dsl).stats(42L);

            assertEquals(5, view.cards().size());

            // 周期型：今日新增用户 3 vs 昨日 5 → 环比 -40.0%、趋势 DOWN（真实涨跌）
            var newUser = view.cards().get(0);
            assertEquals("NEW_USER_TODAY", newUser.key());
            assertEquals(3L, newUser.value());
            assertEquals(5L, newUser.previousValue());
            assertEquals(-40.0, newUser.changeRate());
            assertEquals(StatCardView.TREND_DOWN, newUser.trend());
            assertEquals("人", newUser.unit());

            // 周期型：昨日为 0 时环比记 100%（previousValue==0 且 value>0）
            var newInstance = view.cards().get(1);
            assertEquals("NEW_INSTANCE_TODAY", newInstance.key());
            assertEquals(2L, newInstance.value());
            assertEquals(100.0, newInstance.changeRate());
            assertEquals(StatCardView.TREND_UP, newInstance.trend());

            // 快照型：无历史基线，趋势恒持平（不伪造涨跌）
            var myTodo = view.cards().get(2);
            assertEquals("MY_TODO_TASKS", myTodo.key());
            assertEquals(7L, myTodo.value());
            assertEquals(0.0, myTodo.changeRate());
            assertEquals(StatCardView.TREND_FLAT, myTodo.trend());
            assertEquals("条", myTodo.unit());

            assertEquals(11L, view.cards().get(3).value());
            assertEquals("RUNNING_INSTANCE", view.cards().get(3).key());
            assertEquals(13L, view.cards().get(4).value());
            assertEquals("ACTIVE_API", view.cards().get(4).key());
        }
    }

    @Test
    void statsWithoutLoginShouldReportZeroTodoWithoutQueryingTaskTable() {
        DSLContext dsl = mock(DSLContext.class);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            when(SqlWriters.count(eq(dsl), eq(SqlTables.SYS_USER), any())).thenReturn(3L, 5L);
            when(SqlWriters.count(eq(dsl), eq(SqlTables.WF_INSTANCE_EXT), any())).thenReturn(2L, 0L, 11L);
            when(SqlWriters.count(eq(dsl), eq(SqlTables.SYS_API_RESOURCE), any())).thenReturn(13L);

            WorkbenchStatsView view = new WorkbenchService(dsl).stats(null);

            // 未登录：我的待办恒为 0，且不触发 WF_TASK_EXT 计数查询
            var myTodo = view.cards().get(2);
            assertEquals("MY_TODO_TASKS", myTodo.key());
            assertEquals(0L, myTodo.value());
            assertEquals(StatCardView.TREND_FLAT, myTodo.trend());
            writers.verify(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.WF_TASK_EXT), any()),
                    org.mockito.Mockito.never());
        }
    }
}
