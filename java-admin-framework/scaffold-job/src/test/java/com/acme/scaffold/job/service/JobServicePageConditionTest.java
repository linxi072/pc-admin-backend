package com.acme.scaffold.job.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import com.acme.scaffold.common.api.domain.PageQuery;
import com.acme.scaffold.common.api.domain.PageResult;
import com.acme.scaffold.job.domain.JobQuery;
import com.acme.scaffold.job.entity.SysJob;
import com.acme.scaffold.job.port.JobSchedulerPort;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.OrderField;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 任务分页租户口径回归：buildCondition 不得硬编码 tenant_id=0——租户隔离由
 * SqlWriters.page/count 的 withTenant 统一施加，硬编码会与自动条件叠加导致
 * 强隔离开启时任务列表恒为空。
 */
class JobServicePageConditionTest {

    @Test
    @SuppressWarnings("unchecked")
    void pageConditionShouldNotHardcodeTenantFilter() {
        JobService service = new JobService(mock(DSLContext.class), mock(JobSchedulerPort.class),
                mock(JobHandlerRegistry.class), mock(JobDagService.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.notDeleted(any()))
                    .thenAnswer(inv -> com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
            writers.when(() -> SqlWriters.page(any(DSLContext.class), any(),
                    any(), any(Condition.class), any(PageQuery.class), any()))
                    .thenReturn(PageResult.of(1, 10, 0, List.of()));

            service.page(new JobQuery(null, null, null, null, null, 1, 10));

            ArgumentCaptor<Condition> cond = ArgumentCaptor.forClass(Condition.class);
            writers.verify(() -> SqlWriters.page(any(DSLContext.class),
                    eq(SqlTables.SYS_JOB), eq(SysJob.class), cond.capture(), any(PageQuery.class),
                    any()));
            String sql = cond.getValue().sql();
            // notDeleted 已被桩替换为恒真条件，deleted 过滤无法在此断言；核心口径是不得硬编码 tenant_id。
            assertFalse(sql.contains("tenant_id"),
                    "查询条件不得硬编码 tenant_id（口径由 withTenant 统一施加）：" + sql);
        }
    }
}
