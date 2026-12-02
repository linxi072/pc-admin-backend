package com.acme.scaffold.job.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.job.domain.JobIntervalUnit;
import com.acme.scaffold.job.domain.JobStatus;
import com.acme.scaffold.job.entity.SysJob;
import com.acme.scaffold.job.port.JobDagPort;
import com.acme.scaffold.job.port.JobSchedulerPort;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * DAG 调度编排服务主链路回归：上游成功事件驱动就绪下游即时触发（仅 WAITING 且依赖
 * 全部满足，幂等）、悬空上游视为已满足、手动触发返回实际触发数、调度不可用降级、
 * 三种触发类型的注册分支（CRON / SIMPLE / ONE_TIME）、SIMPLE 间隔非法与未知触发类型
 * 拒绝、删除守卫（被依赖不可删）、WAITING 精确写、就绪判定（缺失任务 / 无依赖 /
 * COMPLETED 或 success_runs>0）、依赖编辑校验（自依赖 / 不存在 / 环）。
 * 持久化与调度引擎均经端口 mock（零静态桩、零 Spring）。
 */
class JobDagServiceChainTest {

    private JobDagPort dagPort;
    private JobSchedulerPort schedulerPort;
    private JobDagService service;

    @BeforeEach
    void setUp() {
        dagPort = mock(JobDagPort.class);
        schedulerPort = mock(JobSchedulerPort.class);
        when(schedulerPort.available()).thenReturn(true);
        service = new JobDagService(dagPort, schedulerPort);
    }

    private static SysJob job(Long id, String status, String triggerType, String dependsOn) {
        SysJob j = new SysJob();
        j.setId(id);
        j.setJobName("job-" + id);
        j.setStatus(status);
        j.setTriggerType(triggerType);
        j.setDependsOn(dependsOn);
        j.setSuccessRuns(0L);
        return j;
    }

    // ------------------------------------------------------------------
    // 成功事件驱动
    // ------------------------------------------------------------------

    @Test
    void onJobSuccessShouldTriggerWaitingReadyDownstream() {
        SysJob upstream = job(1L, JobStatus.RUNNING.name(), "CRON", null);
        upstream.setSuccessRuns(1L);
        SysJob dependent = job(2L, JobStatus.WAITING.name(), "CRON", "[1]");
        dependent.setCronExpression("0 1 * * *");
        when(dagPort.findDependents(1L)).thenReturn(List.of(dependent));
        when(dagPort.findById(1L)).thenReturn(Optional.of(upstream));
        when(schedulerPort.scheduleCron(2L, "0 1 * * *")).thenReturn("sysjob-2");

        service.onJobSuccess(1L);

        verify(schedulerPort).scheduleCron(2L, "0 1 * * *");
        ArgumentCaptor<LocalDateTime> nextFire = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(dagPort).setRunning(eq(2L), eq("sysjob-2"), nextFire.capture());
        assertTrue(nextFire.getValue() != null
                && nextFire.getValue().isAfter(LocalDateTime.now().minusMinutes(1)));
    }

    @Test
    void onJobSuccessShouldSkipNonWaitingOrUnreadyDependents() {
        SysJob running = job(2L, JobStatus.RUNNING.name(), "CRON", "[1]");
        SysJob paused = job(3L, JobStatus.PAUSED.name(), "CRON", "[1]");
        SysJob unready = job(4L, JobStatus.WAITING.name(), "CRON", "[5]");
        when(dagPort.findDependents(1L)).thenReturn(List.of(running, paused, unready));
        when(dagPort.findById(5L)).thenReturn(Optional.of(job(5L, JobStatus.WAITING.name(), "CRON", null)));

        service.onJobSuccess(1L);

        // 仅 WAITING 且依赖满足者触发：RUNNING/PAUSED 幂等跳过，未就绪者不触发
        verify(schedulerPort, never()).scheduleCron(anyLong(), any());
        verify(dagPort, never()).setRunning(anyLong(), any(), any());
    }

    @Test
    void onJobSuccessShouldTreatDeletedUpstreamAsSatisfied() {
        SysJob dependent = job(2L, JobStatus.WAITING.name(), "CRON", "[9]");
        dependent.setCronExpression("0 1 * * *");
        when(dagPort.findDependents(1L)).thenReturn(List.of(dependent));
        when(dagPort.findById(9L)).thenReturn(Optional.empty());
        when(schedulerPort.scheduleCron(eq(2L), any())).thenReturn("sysjob-2");

        service.onJobSuccess(1L);

        // 上游已删除 → 悬空边视为已满足，不永久阻塞下游
        verify(dagPort).setRunning(eq(2L), eq("sysjob-2"), any());
    }

    // ------------------------------------------------------------------
    // 手动触发与降级
    // ------------------------------------------------------------------

    @Test
    void triggerDownstreamShouldReturnTriggeredCountOnly() {
        SysJob ready = job(2L, JobStatus.WAITING.name(), "SIMPLE", null);
        ready.setIntervalValue(5);
        ready.setIntervalUnit("SECONDS");
        SysJob unready = job(3L, JobStatus.WAITING.name(), "CRON", "[5]");
        SysJob running = job(4L, JobStatus.RUNNING.name(), "CRON", null);
        when(dagPort.findDependents(1L)).thenReturn(List.of(ready, unready, running));
        when(dagPort.findById(5L)).thenReturn(Optional.of(job(5L, JobStatus.WAITING.name(), "CRON", null)));
        when(schedulerPort.scheduleInterval(2L, Duration.ofSeconds(5))).thenReturn("sysjob-2");

        int count = service.triggerDownstream(1L);

        assertEquals(1, count);
        verify(schedulerPort).scheduleInterval(2L, Duration.ofSeconds(5));
        verify(dagPort).setRunning(eq(2L), eq("sysjob-2"), any());
    }

    @Test
    void triggerDownstreamShouldDegradeWhenSchedulerUnavailable() {
        SysJob dependent = job(2L, JobStatus.WAITING.name(), "CRON", null);
        dependent.setCronExpression("0 1 * * *");
        when(dagPort.findDependents(1L)).thenReturn(List.of(dependent));
        when(schedulerPort.available()).thenReturn(false);

        assertEquals(0, service.triggerDownstream(1L));

        // 调度引擎不可用 → 降级为不注册、不改状态
        verify(schedulerPort, never()).scheduleCron(anyLong(), any());
        verify(dagPort, never()).setRunning(anyLong(), any(), any());
    }

    @Test
    void triggerDownstreamShouldRejectInvalidSimpleIntervalAndUnknownType() {
        SysJob zeroInterval = job(2L, JobStatus.WAITING.name(), "SIMPLE", null);
        zeroInterval.setIntervalValue(0);
        zeroInterval.setIntervalUnit("SECONDS");
        SysJob nullInterval = job(3L, JobStatus.WAITING.name(), "SIMPLE", null);
        SysJob badUnit = job(4L, JobStatus.WAITING.name(), "SIMPLE", null);
        badUnit.setIntervalValue(5);
        badUnit.setIntervalUnit("WEEKS");
        SysJob unknownType = job(5L, JobStatus.WAITING.name(), "MAGIC", null);
        when(dagPort.findDependents(1L)).thenReturn(List.of(zeroInterval, nullInterval, badUnit, unknownType));

        assertEquals(0, service.triggerDownstream(1L));

        verify(schedulerPort, never()).scheduleInterval(anyLong(), any());
        verify(dagPort, never()).setRunning(anyLong(), any(), any());
    }

    @Test
    void triggerDownstreamShouldScheduleOneTimeAboutNowPlusTwoSeconds() {
        SysJob dependent = job(2L, JobStatus.WAITING.name(), "ONE_TIME", null);
        when(dagPort.findDependents(1L)).thenReturn(List.of(dependent));
        when(schedulerPort.scheduleOneTime(eq(2L), any())).thenReturn("uuid-2");

        Instant before = Instant.now();
        assertEquals(1, service.triggerDownstream(1L));

        ArgumentCaptor<Instant> fireAt = ArgumentCaptor.forClass(Instant.class);
        verify(schedulerPort).scheduleOneTime(eq(2L), fireAt.capture());
        // 一次性分支固定 now+2s（给调度引擎留缓冲），落窗校验而非精确相等
        assertTrue(fireAt.getValue().isAfter(before));
        assertTrue(fireAt.getValue().isBefore(before.plusSeconds(5)));
        verify(dagPort).setRunning(eq(2L), eq("uuid-2"), any());
    }

    // ------------------------------------------------------------------
    // 守卫与查询委托
    // ------------------------------------------------------------------

    @Test
    void assertNoDependentsShouldGuardDanglingDependency() {
        when(dagPort.dependentIds(1L)).thenReturn(List.of(2L, 3L));
        assertEquals("该任务被其他任务依赖，无法删除，请先解除依赖: [2, 3]",
                assertThrows(BusinessException.class, () -> service.assertNoDependents(1L)).getMessage());

        when(dagPort.dependentIds(7L)).thenReturn(List.of());
        service.assertNoDependents(7L);
    }

    @Test
    void setWaitingShouldDelegateExactStatusWrite() {
        service.setWaiting(5L);
        verify(dagPort).setStatus(5L, JobStatus.WAITING.name());
    }

    @Test
    void dependentsQueriesShouldDelegateToPort() {
        when(dagPort.dependentIds(1L)).thenReturn(List.of(2L));
        when(dagPort.dependentsMap(Set.of(1L, 2L))).thenReturn(Map.of(1L, List.of(2L), 2L, List.of()));

        assertEquals(List.of(2L), service.dependentsOf(1L));
        assertEquals(Map.of(1L, List.of(2L), 2L, List.of()), service.dependentsMap(Set.of(1L, 2L)));
    }

    // ------------------------------------------------------------------
    // 就绪判定
    // ------------------------------------------------------------------

    @Test
    void isReadyShouldHandleMissingJobNoDepsAndSatisfiedUpstream() {
        when(dagPort.findById(9L)).thenReturn(Optional.empty());
        assertFalse(service.isReady(9L));

        when(dagPort.findById(1L)).thenReturn(Optional.of(job(1L, JobStatus.RUNNING.name(), "CRON", null)));
        assertTrue(service.isReady(1L));

        when(dagPort.findById(2L)).thenReturn(Optional.of(job(2L, JobStatus.WAITING.name(), "CRON", null)));
        SysJob consumer = job(3L, JobStatus.WAITING.name(), "CRON", "[2]");

        // COMPLETED 或 success_runs>0 均算「至少成功一次」
        when(dagPort.findById(3L)).thenReturn(Optional.of(consumer));
        SysJob completed = job(2L, JobStatus.COMPLETED.name(), "CRON", null);
        when(dagPort.findById(2L)).thenReturn(Optional.of(completed));
        assertTrue(service.isReady(3L));

        SysJob succeeded = job(2L, JobStatus.PAUSED.name(), "CRON", null);
        succeeded.setSuccessRuns(2L);
        when(dagPort.findById(2L)).thenReturn(Optional.of(succeeded));
        assertTrue(service.isReady(3L));

        SysJob neverRan = job(2L, JobStatus.PAUSED.name(), "CRON", null);
        when(dagPort.findById(2L)).thenReturn(Optional.of(neverRan));
        assertFalse(service.isReady(3L));
    }

    // ------------------------------------------------------------------
    // 依赖编辑校验
    // ------------------------------------------------------------------

    @Test
    void validateDependencyEditShouldRejectSelfMissingAndCycle() {
        when(dagPort.allIds()).thenReturn(Set.of(1L, 2L));

        assertEquals("任务不能依赖自身", assertThrows(BusinessException.class,
                () -> service.validateDependencyEdit(1L, List.of(1L))).getMessage());
        assertEquals("依赖的任务不存在: 99", assertThrows(BusinessException.class,
                () -> service.validateDependencyEdit(1L, List.of(99L))).getMessage());

        // 1 依赖 2，而 2 已依赖 1 → 环
        SysJob other = job(2L, JobStatus.RUNNING.name(), "CRON", "[1]");
        when(dagPort.findById(2L)).thenReturn(Optional.of(other));
        assertEquals("依赖配置存在环，无法保存", assertThrows(BusinessException.class,
                () -> service.validateDependencyEdit(1L, List.of(2L))).getMessage());
    }

    @Test
    void validateDependencyEditShouldAcceptAcyclicAndEmptyDeps() {
        when(dagPort.allIds()).thenReturn(Set.of(1L, 2L, 3L));
        SysJob other = job(2L, JobStatus.RUNNING.name(), "CRON", "[3]");
        when(dagPort.findById(2L)).thenReturn(Optional.of(other));

        // 1 → 2 → 3 无环
        service.validateDependencyEdit(1L, List.of(2L));
        // 空依赖直接放行（清空依赖即解除编排）
        service.validateDependencyEdit(1L, List.of());
        service.validateDependencyEdit(1L, null);
    }
}
