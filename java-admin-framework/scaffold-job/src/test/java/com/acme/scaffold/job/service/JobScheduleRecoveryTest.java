package com.acme.scaffold.job.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.job.domain.JobIntervalUnit;
import com.acme.scaffold.job.entity.SysJob;
import com.acme.scaffold.job.port.JobSchedulerPort;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 用户任务调度恢复回归：RAMJobStore 重启不持久化触发器，启动时须按 sys_job 中
 * RUNNING / WAITING 任务重建调度（一次性任务区分补跑/失败跳过；依赖就绪的 WAITING
 * 任务恢复注册并翻回 RUNNING）。
 */
class JobScheduleRecoveryTest {

    private JobSchedulerPort schedulerPort;
    private JobDagService dagService;
    private JobHandlerRegistry registry;
    private JobScheduleRecovery recovery;
    private MockedStatic<SqlWriters> writers;

    @BeforeEach
    void setUp() {
        schedulerPort = mock(JobSchedulerPort.class);
        dagService = mock(JobDagService.class);
        registry = mock(JobHandlerRegistry.class);
        when(registry.contains(any())).thenReturn(true);
        when(schedulerPort.available()).thenReturn(true);
        recovery = new JobScheduleRecovery(mock(DSLContext.class), schedulerPort, dagService, registry);
        writers = mockStatic(SqlWriters.class);
        writers.when(() -> SqlWriters.insert(any(DSLContext.class), any(), any()))
                .thenAnswer(inv -> null);
        writers.when(() -> SqlWriters.withTenant(any(), any()))
                .thenAnswer(inv -> inv.getArgument(1));
        writers.when(() -> SqlWriters.notDeleted(any()))
                .thenAnswer(inv -> com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
    }

    @AfterEach
    void tearDown() {
        writers.close();
    }

    private void givenJobs(SysJob... jobs) {
        writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_JOB),
                eq(SysJob.class), any(Condition.class))).thenReturn(List.of(jobs));
    }

    private static SysJob job(Long id, String status, String type) {
        SysJob job = new SysJob();
        job.setId(id);
        job.setJobName("任务" + id);
        job.setTaskKey("demo");
        job.setTriggerType(type);
        job.setStatus(status);
        return job;
    }

    @Test
    void cronJobShouldBeReRegisteredWithNextFireTime() {
        SysJob job = job(1L, "RUNNING", "CRON");
        job.setCronExpression("0 * * * *");
        givenJobs(job);
        when(schedulerPort.scheduleCron(1L, "0 * * * *")).thenReturn("sysjob-1");

        recovery.run(null);

        verify(schedulerPort).scheduleCron(1L, "0 * * * *");
        ArgumentCaptor<SysJob> patch = ArgumentCaptor.forClass(SysJob.class);
        writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.SYS_JOB),
                eq(1L), patch.capture()));
        assertEquals("sysjob-1", patch.getValue().getSchedulerRef());
        assertNotNull(patch.getValue().getNextFireTime());
    }

    @Test
    void recurringOneTimeMissedInDowntimeShouldCatchUp() {
        SysJob job = job(2L, "RUNNING", "ONE_TIME");
        job.setOneTimeAt(LocalDateTime.now().minusMinutes(5));
        givenJobs(job);
        when(schedulerPort.scheduleOneTime(eq(2L), any(java.time.Instant.class)))
                .thenReturn("one-time-2");

        recovery.run(null);

        ArgumentCaptor<java.time.Instant> fireAt = ArgumentCaptor.forClass(java.time.Instant.class);
        verify(schedulerPort).scheduleOneTime(same(2L), fireAt.capture());
        // 补跑触发时间应已被提前到启动时刻（±10s 容差）
        assertNotNull(fireAt.getValue());
        org.junit.jupiter.api.Assertions.assertTrue(
                Math.abs(fireAt.getValue().toEpochMilli() - System.currentTimeMillis()) < 10_000,
                "过期一次性任务应立即补跑");
        ArgumentCaptor<SysJob> patch = ArgumentCaptor.forClass(SysJob.class);
        writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.SYS_JOB),
                eq(2L), patch.capture()));
        assertNotNull(patch.getValue().getNextFireTime());
    }

    @Test
    void failedOverdueOneTimeShouldNotAutoRetry() {
        SysJob job = job(3L, "RUNNING", "ONE_TIME");
        job.setOneTimeAt(LocalDateTime.now().minusMinutes(5));
        job.setLastStatus("FAILED");
        givenJobs(job);

        recovery.run(null);

        verify(schedulerPort, never()).scheduleOneTime(any(), any());
        verify(schedulerPort, never()).scheduleCron(any(), any());
        writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), any(), any(), any()),
                never());
        writers.verify(() -> SqlWriters.updateByIdWithNulls(any(DSLContext.class), any(), any(),
                any(), any()), never());
    }

    @Test
    void waitingJobWithUnsatisfiedDepsShouldStayWaiting() {
        SysJob job = job(4L, "WAITING", "CRON");
        job.setCronExpression("0 * * * *");
        givenJobs(job);
        when(dagService.isReady(4L)).thenReturn(false);

        recovery.run(null);

        verify(schedulerPort, never()).scheduleCron(any(), any());
        writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), any(), any(), any()),
                never());
    }

    @Test
    void waitingJobWithDepsSatisfiedWhileDownShouldBeReactivated() {
        SysJob job = job(5L, "WAITING", "SIMPLE");
        job.setIntervalValue(5);
        job.setIntervalUnit("minutes");
        givenJobs(job);
        when(dagService.isReady(5L)).thenReturn(true);
        when(schedulerPort.scheduleInterval(eq(5L), any(java.time.Duration.class)))
                .thenReturn("sysjob-5");

        recovery.run(null);

        verify(schedulerPort).scheduleInterval(eq(5L), any(java.time.Duration.class));
        ArgumentCaptor<SysJob> patch = ArgumentCaptor.forClass(SysJob.class);
        writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.SYS_JOB),
                eq(5L), patch.capture()));
        assertEquals("RUNNING", patch.getValue().getStatus(), "依赖已满足的 WAITING 任务应翻回 RUNNING");
        assertEquals("sysjob-5", patch.getValue().getSchedulerRef());
        assertNotNull(patch.getValue().getNextFireTime());
    }

    @Test
    void missingHandlerOrIncompleteIntervalShouldSkip() {
        SysJob noHandler = job(6L, "RUNNING", "CRON");
        noHandler.setCronExpression("0 * * * *");
        noHandler.setTaskKey("gone");
        SysJob badInterval = job(7L, "RUNNING", "SIMPLE");
        givenJobs(noHandler, badInterval);
        when(registry.contains("gone")).thenReturn(false);

        recovery.run(null);

        verify(schedulerPort, never()).scheduleCron(any(), any());
        verify(schedulerPort, never()).scheduleInterval(any(), any());
        writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), any(), any(), any()),
                never());
    }

    @Test
    void schedulerUnavailableShouldSkipEntireRecovery() {
        when(schedulerPort.available()).thenReturn(false);
        givenJobs(job(8L, "RUNNING", "CRON"));

        recovery.run(null);

        verify(schedulerPort, never()).scheduleCron(any(), any());
    }

    @Test
    void oneTimeWithoutFireTimeShouldSkip() {
        SysJob job = job(9L, "RUNNING", "ONE_TIME");
        givenJobs(job);

        recovery.run(null);

        verify(schedulerPort, never()).scheduleOneTime(any(), any());
        writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), any(), any(), any()),
                never());
    }

    @Test
    void futureOneTimeShouldKeepOriginalFireTime() {
        SysJob job = job(10L, "RUNNING", "ONE_TIME");
        job.setOneTimeAt(LocalDateTime.now().plusHours(1));
        givenJobs(job);
        when(schedulerPort.scheduleOneTime(eq(10L), any(java.time.Instant.class)))
                .thenReturn("one-time-10");

        recovery.run(null);

        ArgumentCaptor<java.time.Instant> fireAt = ArgumentCaptor.forClass(java.time.Instant.class);
        verify(schedulerPort).scheduleOneTime(same(10L), fireAt.capture());
        org.junit.jupiter.api.Assertions.assertEquals(
                job.getOneTimeAt().atZone(java.time.ZoneId.systemDefault()).toInstant(),
                fireAt.getValue());
        ArgumentCaptor<SysJob> patch = ArgumentCaptor.forClass(SysJob.class);
        writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.SYS_JOB),
                eq(10L), patch.capture()));
        // RUNNING 任务恢复不改状态（SysJob 默认 status=PAUSED，未被显式赋值即保持默认）
        org.junit.jupiter.api.Assertions.assertNotEquals("RUNNING", patch.getValue().getStatus());
    }

    @Test
    void recoveryShouldRunInBypassScopeAndRestoreAfterwards() {
        SysJob job = job(11L, "RUNNING", "ONE_TIME");
        job.setOneTimeAt(LocalDateTime.now().minusMinutes(1));
        // 捕获恢复扫描执行期间的作用域状态
        writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_JOB),
                eq(SysJob.class), any(Condition.class))).thenAnswer(inv -> {
            org.junit.jupiter.api.Assertions.assertTrue(
                    com.acme.scaffold.common.tenant.TenantContext.isBypass(),
                    "恢复扫描须在跨租户旁路作用域内（否则 enforce 下其他租户任务漏恢复）");
            return List.of();
        });

        recovery.run(null);

        assertNull(com.acme.scaffold.common.tenant.TenantContext.current(),
                "恢复结束后不得残留租户作用域");
    }
}
