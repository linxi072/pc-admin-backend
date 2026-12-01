package com.acme.scaffold.job.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.job.domain.JobHandler;
import com.acme.scaffold.job.entity.SysJob;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.DynamicMapper;
import com.acme.scaffold.mybatis.dsl.DynamicStatement;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 任务执行结果回写回归：
 * <ul>
 *   <li>ONE_TIME 失败不终态化（不置 COMPLETED），成功才终态化并清空下次执行时间；</li>
 *   <li>统计计数以相对自增（total_runs = total_runs + 1）写回，不依赖启动快照；</li>
 *   <li>版本 CAS 冲突时重读最新行并重试成功。</li>
 * </ul>
 */
class JobExecutorTest {

    private DynamicMapper mapper;
    private JobHandlerRegistry registry;
    private JobDagService dagService;
    private JobExecutor executor;
    private JobHandler handler;

    @BeforeEach
    void setUp() {
        mapper = mock(DynamicMapper.class);
        when(mapper.update(any(DynamicStatement.class))).thenReturn(1);
        registry = mock(JobHandlerRegistry.class);
        dagService = mock(JobDagService.class);
        executor = new JobExecutor(new DSLContext(mapper), registry, dagService);
        handler = mock(JobHandler.class);
    }

    @Test
    void oneTimeFailureShouldNotBeCompleted() throws Exception {
        SysJob job = baseJob("one_time");
        job.setVersion(1);
        when(registry.find("demo")).thenReturn(Optional.of(handler));
        doThrow(new IllegalStateException("boom")).when(handler).execute(any());

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubCommon(writers, job);
            executor.run(1L);
            DynamicStatement stmt = captureLastUpdate();
            String sql = stmt.rawSql();
            List<Object> binds = stmt.getBinds();

            assertFalse(sql.contains(", status = ?"), "ONE_TIME 失败不得写入终态 status");
            assertTrue(binds.contains("FAILED"));
            assertFalse(binds.contains("COMPLETED"));
            assertTrue(sql.contains("failure_runs = (failure_runs + ?)"));
            assertEquals(1, countNullBinds(binds), "失败仅 next_fire_time 置 NULL");
        }
    }

    @Test
    void oneTimeSuccessShouldBeCompletedAndClearNextFireTime() {
        SysJob job = baseJob("one_time");
        job.setVersion(1);
        when(registry.find("demo")).thenReturn(Optional.of(handler));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubCommon(writers, job);
            executor.run(1L);
            DynamicStatement stmt = captureLastUpdate();
            String sql = stmt.rawSql();
            List<Object> binds = stmt.getBinds();

            assertTrue(sql.contains(", status = ?"), "ONE_TIME 成功须终态化");
            assertTrue(binds.contains("COMPLETED"));
            assertTrue(binds.contains("SUCCESS"));
            assertTrue(sql.contains("next_fire_time = ?"), "终态时须清空 next_fire_time");
            assertTrue(sql.contains("last_error = ?"), "成功须清空历史错误");
            assertEquals(2, countNullBinds(binds), "last_error 与 next_fire_time 均置 NULL");
        }
    }

    @Test
    void recurringSuccessShouldKeepNextFireTimeAndNotComplete() {
        SysJob job = baseJob("simple");
        job.setIntervalValue(5);
        job.setIntervalUnit("minutes");
        job.setVersion(3);
        when(registry.find("demo")).thenReturn(Optional.of(handler));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubCommon(writers, job);
            executor.run(1L);
            DynamicStatement stmt = captureLastUpdate();
            String sql = stmt.rawSql();
            List<Object> binds = stmt.getBinds();

            assertFalse(sql.contains(", status = ?"));
            assertFalse(binds.contains("COMPLETED"));
            assertTrue(sql.contains("next_fire_time = ?"));
            assertEquals(1, countNullBinds(binds), "仅 last_error 置 NULL，next_fire_time 为具体时间");
        }
    }

    @Test
    void countersShouldBeRelativeIncrementsNotSnapshotValues() {
        SysJob job = baseJob("simple");
        job.setIntervalValue(5);
        job.setIntervalUnit("minutes");
        job.setTotalRuns(100L);
        job.setSuccessRuns(98L);
        job.setFailureRuns(2L);
        job.setVersion(7);
        when(registry.find("demo")).thenReturn(Optional.of(handler));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubCommon(writers, job);
            executor.run(1L);
            String sql = captureLastUpdate().rawSql();

            assertTrue(sql.contains("total_runs = (total_runs + ?)"));
            assertTrue(sql.contains("success_runs = (success_runs + ?)"));
            assertTrue(sql.contains("version = (version + ?)"));
            assertFalse(sql.contains("100"), "不得把快照计数写死为绝对值");
            assertFalse(sql.contains("98"));
        }
    }

    @Test
    void casConflictShouldRefetchAndRetry() {
        SysJob stale = baseJob("simple");
        stale.setIntervalValue(5);
        stale.setIntervalUnit("minutes");
        stale.setVersion(1);
        SysJob fresh = baseJob("simple");
        fresh.setIntervalValue(5);
        fresh.setIntervalUnit("minutes");
        fresh.setVersion(2);
        when(registry.find("demo")).thenReturn(Optional.of(handler));
        when(mapper.update(any(DynamicStatement.class))).thenReturn(0, 1);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubCommon(writers, null);
            // 第一次 fetchById：run() 加载；第二次：CAS 冲突后重读
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_JOB),
                    eq(SysJob.class), anyLong()))
                    .thenReturn(stale, fresh);
            executor.run(1L);

            writers.verify(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_JOB),
                    eq(SysJob.class), anyLong()), times(2));
            List<Object> binds = captureLastUpdate().getBinds();
            assertTrue(binds.contains(1), "首次冲突尝试应带旧版本号");
            assertTrue(binds.contains(2), "重试须以最新版本号作为 CAS 条件");
        }
    }

    @Test
    void handlerShouldRunUnderJobTenantScopeAndRestoreAfterwards() throws Exception {
        SysJob job = baseJob("simple");
        job.setIntervalValue(5);
        job.setIntervalUnit("minutes");
        job.setTenantId(7L);
        job.setVersion(1);
        when(registry.find("demo")).thenReturn(Optional.of(handler));
        org.mockito.Mockito.doAnswer(inv -> {
            // handler 执行期间应处于任务自身租户作用域（Quartz 线程本无作用域）
            assertEquals(7L, com.acme.scaffold.common.tenant.TenantContext.current().tenantId());
            return null;
        }).when(handler).execute(any());

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubCommon(writers, job);
            executor.run(1L);
        }

        assertNull(com.acme.scaffold.common.tenant.TenantContext.current(),
                "执行结束后不得残留租户作用域（线程池复用防串台）");
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private static SysJob baseJob(String triggerType) {
        SysJob job = new SysJob();
        job.setId(1L);
        job.setJobName("演示任务");
        job.setTaskKey("demo");
        job.setTriggerType(triggerType);
        job.setStatus("RUNNING");
        job.setOneTimeAt(LocalDateTime.now().minusMinutes(1));
        job.setTotalRuns(0L);
        job.setSuccessRuns(0L);
        job.setFailureRuns(0L);
        return job;
    }

    /** 公共静态桩：租户谓词透传（fetchById 由各用例自行编排，void 静态方法默认静默）。 */
    private void stubCommon(MockedStatic<SqlWriters> writers, SysJob job) {
        writers.when(() -> SqlWriters.withTenant(any(), any()))
                .thenAnswer(inv -> inv.getArgument(1));
        if (job != null) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_JOB),
                    eq(SysJob.class), anyLong())).thenReturn(job);
        }
    }

    private static long countNullBinds(List<Object> binds) {
        return binds.stream().filter(Objects::isNull).count();
    }

    private DynamicStatement captureLastUpdate() {
        ArgumentCaptor<DynamicStatement> captor = ArgumentCaptor.forClass(DynamicStatement.class);
        verify(mapper, atLeastOnce()).update(captor.capture());
        DynamicStatement last = captor.getValue();
        assertNotNull(last);
        assertTrue(last.rawSql().startsWith("UPDATE"), "捕获的应是 UPDATE 语句：" + last.rawSql());
        return last;
    }
}
