package com.acme.scaffold.workflow.monitor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.api.domain.PageResult;
import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.realtime.service.RealtimePushService;
import com.acme.scaffold.system.user.domain.model.SysUser;
import com.acme.scaffold.workflow.definition.domain.DefinitionVersionView;
import com.acme.scaffold.workflow.engine.domain.repository.WorkflowEnginePort;
import com.acme.scaffold.workflow.instance.domain.model.WfApprovalRecord;
import com.acme.scaffold.workflow.instance.domain.model.WfInstanceExt;
import com.acme.scaffold.workflow.monitor.config.WorkflowMonitorProperties;
import com.acme.scaffold.workflow.monitor.domain.MonitorStatsView;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 流程监控服务回归：定义挂起/激活守卫（404/幂等拒绝 409）、催办守卫链
 * （任务不存在 404 → 未认领 409 → 最小间隔 429 防轰炸）与推送+落库同事务、
 * 统计摘要装配、超期任务视图映射（扩展表标题回填、扩展缺失降级）。
 */
class WorkflowMonitorServiceTest {

    private WorkflowEnginePort engine;
    private DSLContext dsl;
    private SecurityContextFacade securityContextFacade;
    private RealtimePushService realtimePushService;
    private WorkflowMonitorService monitorService;

    @BeforeEach
    void setUp() {
        engine = mock(WorkflowEnginePort.class);
        dsl = mock(DSLContext.class);
        securityContextFacade = mock(SecurityContextFacade.class);
        realtimePushService = mock(RealtimePushService.class);
        monitorService = new WorkflowMonitorService(engine, dsl, securityContextFacade,
                new WorkflowMonitorProperties(), realtimePushService);
    }

    private static WorkflowEnginePort.TaskInfo task(String taskId, String processInstanceId,
                                                    Long assigneeUserId, LocalDateTime dueAt) {
        return new WorkflowEnginePort.TaskInfo(taskId, "exec-1", processInstanceId, "activity-1",
                "经理审批", assigneeUserId, dueAt, null);
    }

    private static CurrentPrincipal principal() {
        return new CurrentPrincipal(88L, "admin", "管理员", 7L, "admin-web", 1,
                Set.of("ADMIN"), Set.of());
    }

    // ------------------------------------------------------------------
    // 定义生命周期守卫
    // ------------------------------------------------------------------

    @Test
    void suspendDefinitionMissingShouldReturn404() {
        when(engine.processDefinitionState("def-404")).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> monitorService.suspendDefinition("def-404"));
        assertEquals("流程定义不存在: def-404", ex.getMessage());
        verify(engine, never()).suspendDefinition(anyString());
    }

    @Test
    void suspendAlreadySuspendedShouldBeIdempotentReject() {
        when(engine.processDefinitionState("def-1")).thenReturn(
                new WorkflowEnginePort.ProcessDefinitionState("def-1", "leave", 1, true, "请假"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> monitorService.suspendDefinition("def-1"));
        assertEquals("流程定义已处于挂起状态，无需重复挂起", ex.getMessage());
        verify(engine, never()).suspendDefinition(anyString());
    }

    @Test
    void suspendActiveDefinitionShouldDelegate() {
        when(engine.processDefinitionState("def-1")).thenReturn(
                new WorkflowEnginePort.ProcessDefinitionState("def-1", "leave", 1, false, "请假"));

        monitorService.suspendDefinition("def-1");

        verify(engine).suspendDefinition("def-1");
    }

    @Test
    void activateAlreadyActiveShouldBeIdempotentReject() {
        when(engine.processDefinitionState("def-1")).thenReturn(
                new WorkflowEnginePort.ProcessDefinitionState("def-1", "leave", 1, false, "请假"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> monitorService.activateDefinition("def-1"));
        assertEquals("流程定义已处于激活状态，无需重复激活", ex.getMessage());
        verify(engine, never()).activateDefinition(anyString());
    }

    @Test
    void activateSuspendedDefinitionShouldDelegate() {
        when(engine.processDefinitionState("def-1")).thenReturn(
                new WorkflowEnginePort.ProcessDefinitionState("def-1", "leave", 1, true, "请假"));

        monitorService.activateDefinition("def-1");

        verify(engine).activateDefinition("def-1");
    }

    // ------------------------------------------------------------------
    // 催办守卫链
    // ------------------------------------------------------------------

    @Test
    void remindMissingTaskShouldReturn404() {
        when(securityContextFacade.requireCurrentPrincipal()).thenReturn(principal());
        when(engine.getTask("task-404")).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> monitorService.remind("task-404"));
        assertEquals("任务不存在或已完成", ex.getMessage());
    }

    @Test
    void remindUnclaimedTaskShouldReturn409() {
        when(securityContextFacade.requireCurrentPrincipal()).thenReturn(principal());
        when(engine.getTask("task-1")).thenReturn(task("task-1", "proc-1", null, LocalDateTime.now()));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> monitorService.remind("task-1"));
        assertEquals("任务尚未认领，无办理人可催办", ex.getMessage());
    }

    @Test
    void remindTooFrequentShouldReturn429WithIntervalHint() {
        when(securityContextFacade.requireCurrentPrincipal()).thenReturn(principal());
        when(engine.getTask("task-1")).thenReturn(task("task-1", "proc-1", 2L, LocalDateTime.now()));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            // 5 分钟前刚催办过，最小间隔默认 30 分钟 → 429
            WfApprovalRecord recent = new WfApprovalRecord();
            recent.setOccurredAt(LocalDateTime.now().minusMinutes(5));
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.WF_APPROVAL_RECORD),
                    eq(WfApprovalRecord.class), any(), any())).thenReturn(List.of(recent));

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> monitorService.remind("task-1"));
            assertTrue(ex.getMessage().contains("催办太频繁"));
            assertTrue(ex.getMessage().contains("30 分钟"));
        }
        verify(realtimePushService, never()).sendToUsers(anyCollection(), anyString(), any());
    }

    @Test
    void remindShouldPushAndRecordInSameTransaction() {
        when(securityContextFacade.requireCurrentPrincipal()).thenReturn(principal());
        when(engine.getTask("task-1")).thenReturn(task("task-1", "proc-1", 2L, LocalDateTime.now()));
        when(realtimePushService.sendToUsers(anyCollection(), anyString(), any())).thenReturn(1);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.WF_APPROVAL_RECORD),
                    eq(WfApprovalRecord.class), any(), any())).thenReturn(List.of());

            monitorService.remind("task-1");

            // 实时提醒推送给当前办理人，类型为待办催办
            verify(realtimePushService).sendToUsers(eq(List.of(2L)),
                    eq(RealtimePushService.TYPE_TODO_REMINDER), any());
            // 催办记录复用审批记录表（action=REMIND），opinion 记录最小间隔供审计
            ArgumentCaptor<WfApprovalRecord> captor = ArgumentCaptor.forClass(WfApprovalRecord.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.WF_APPROVAL_RECORD),
                    captor.capture()));
            WfApprovalRecord record = captor.getValue();
            assertEquals("REMIND", record.getAction());
            assertEquals(88L, record.getOperatorUserId());
            assertEquals("task-1", record.getTaskId());
            assertTrue(record.getOperationId().startsWith("remind-task-1-"));
            assertEquals("minInterval=30", record.getOpinion());
        }
    }

    // ------------------------------------------------------------------
    // 统计与超期任务读面
    // ------------------------------------------------------------------

    @Test
    void statsShouldAssembleFiveCounters() {
        when(engine.countOverdueTasks(any())).thenReturn(7L);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            // 调用顺序：running → pending(WF_TASK_EXT) → todayStarted → todayFinished
            writers.when(() -> SqlWriters.count(any(DSLContext.class), any(), any()))
                    .thenReturn(5L, 2L, 3L, 1L);

            MonitorStatsView stats = monitorService.stats();

            assertEquals(5L, stats.runningInstances());
            assertEquals(7L, stats.overdueTasks());
            assertEquals(2L, stats.pendingTasks());
            assertEquals(3L, stats.todayStarted());
            assertEquals(1L, stats.todayFinished());
        }
    }

    @Test
    void overdueTasksEmptyShouldReturnEmptyPage() {
        when(engine.countOverdueTasks(any())).thenReturn(0L);

        PageResult<com.acme.scaffold.workflow.monitor.domain.OverdueTaskView> page =
                monitorService.overdueTasks(1, 20);

        assertEquals(0L, page.total());
        assertTrue(page.records().isEmpty());
    }

    @Test
    void overdueTasksShouldBackfillInstanceTitleAndUsername() {
        when(engine.countOverdueTasks(any())).thenReturn(1L);
        when(engine.overdueTasks(any(), eq(0), eq(20))).thenReturn(List.of(
                task("task-1", "proc-1", 2L, LocalDateTime.now().minusHours(2)),
                task("task-2", "proc-missing", 3L, LocalDateTime.now().minusHours(1))));

        WfInstanceExt ext = new WfInstanceExt();
        ext.setProcessInstanceId("proc-1");
        ext.setTitle("请假申请");
        ext.setBusinessId("BIZ-1");
        SysUser user = new SysUser();
        user.setId(2L);
        user.setUsername("bob");

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.WF_INSTANCE_EXT),
                    eq(WfInstanceExt.class), any())).thenReturn(List.of(ext));
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_USER),
                    eq(SysUser.class), any())).thenReturn(List.of(user));

            PageResult<com.acme.scaffold.workflow.monitor.domain.OverdueTaskView> page =
                    monitorService.overdueTasks(1, 20);

            assertEquals(1L, page.total());
            assertEquals(2, page.records().size());
            var first = page.records().get(0);
            assertEquals("task-1", first.taskId());
            // 扩展表命中的实例：回填标题与业务单号，办理人姓名经批量 IN 装载
            assertEquals("请假申请", first.instanceTitle());
            assertEquals("BIZ-1", first.businessId());
            assertEquals("bob", first.assigneeUsername());
            assertTrue(first.overdueMinutes() >= 120);
            // 扩展表缺失的实例（并发清理等）：标题/业务单号降级为 null，行不丢失
            var second = page.records().get(1);
            assertNull(second.instanceTitle());
            assertNull(second.businessId());
        }
    }

    @Test
    void definitionVersionsShouldMapToViews() {
        when(engine.definitionVersions("leave")).thenReturn(List.of(
                new WorkflowEnginePort.DefinitionVersion("def-1", 2, "请假v2", "leave", false,
                        "deploy-1", LocalDateTime.now()),
                new WorkflowEnginePort.DefinitionVersion("def-0", 1, "请假v1", "leave", true,
                        "deploy-0", LocalDateTime.now())));

        List<DefinitionVersionView> views = monitorService.definitionVersions("leave");

        assertEquals(2, views.size());
        assertEquals("leave", views.get(0).key());
        assertEquals(2, views.get(0).version());
        assertEquals(1, views.get(1).version());
    }
}
