package com.acme.scaffold.workflow.admin.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlStatement;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.realtime.service.RealtimePushService;
import com.acme.scaffold.workflow.engine.domain.repository.WorkflowEnginePort;
import com.acme.scaffold.workflow.instance.domain.model.WfApprovalRecord;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 流程实例治理服务主链路回归（管理员面，与个人面守卫更严）：重新指派（目标为空 400 /
 * 实例 404 / 已结束 409 / 无活跃任务 409；逐任务改派 + 回写任务扩展表 + REASSIGN 审计；
 * 推送在事务提交后触发、无事务时即时推送）、挂起/恢复的幂等拒绝（已挂起/未挂起 409）
 * 与 SUSPEND/RESUME 审计、跨版本迁移（目标为空 400 / 与当前一致 400 / 目标定义不存在
 * 404；迁移成功回写实例扩展表 + MIGRATE 审计含 to=）。持久层经 mockStatic(SqlWriters)，
 * 事务同步经 TransactionSynchronizationManager 真实状态切换。
 */
class WorkflowInstanceAdminServiceChainTest {

    private WorkflowEnginePort engine;
    private DSLContext dsl;
    private SecurityContextFacade security;
    private RealtimePushService realtimePushService;
    private WorkflowInstanceAdminService service;
    private SqlStatement<com.acme.scaffold.mybatis.dsl.Record> updateStmt;

    @BeforeEach
    void setUp() {
        engine = mock(WorkflowEnginePort.class);
        dsl = mock(DSLContext.class);
        security = mock(SecurityContextFacade.class);
        realtimePushService = mock(RealtimePushService.class);
        service = new WorkflowInstanceAdminService(engine, dsl, security, realtimePushService);

        CurrentPrincipal principal = new CurrentPrincipal(
                1L, "admin", "Admin", 7L, "admin-web", 1, Set.of(), Set.of());
        when(security.requireCurrentPrincipal()).thenReturn(principal);

        @SuppressWarnings("unchecked")
        SqlStatement<com.acme.scaffold.mybatis.dsl.Record> stmt = mock(SqlStatement.class);
        updateStmt = stmt;
        // 显式类型化 matcher 消除 set(Field,T)/set(Field,Field) 与 where(Condition...)/where(Collection) 重载歧义
        when(stmt.set(org.mockito.ArgumentMatchers.<com.acme.scaffold.mybatis.dsl.Field<Object>>any(),
                org.mockito.ArgumentMatchers.<Object>any())).thenReturn(stmt);
        when(stmt.where(org.mockito.ArgumentMatchers.<com.acme.scaffold.mybatis.dsl.Condition>any()))
                .thenReturn(stmt);
        when(stmt.execute()).thenReturn(1);
        when(dsl.update(any())).thenReturn(stmt);
    }

    private static WorkflowEnginePort.TaskInfo task(String taskId, Long assignee) {
        return new WorkflowEnginePort.TaskInfo(taskId, "exec-1", "pi-1", "act-1",
                "审批", assignee, null, null);
    }

    private void stubRunningInstance() {
        when(engine.status("pi-1")).thenReturn("RUNNING");
    }

    // ------------------------------------------------------------------
    // 重新指派
    // ------------------------------------------------------------------

    @Test
    void reassignShouldRejectNullTargetMissingInstanceFinishedAndNoTasks() {
        assertEquals("目标办理人不能为空", assertThrows(BusinessException.class,
                () -> service.reassign("pi-1", null)).getMessage());

        when(engine.status("pi-1")).thenReturn("UNKNOWN");
        assertEquals("流程实例不存在: pi-1", assertThrows(BusinessException.class,
                () -> service.reassign("pi-1", 9L)).getMessage());

        when(engine.status("pi-1")).thenReturn("COMPLETED");
        assertEquals("流程实例已结束，无法操作", assertThrows(BusinessException.class,
                () -> service.reassign("pi-1", 9L)).getMessage());

        stubRunningInstance();
        when(engine.activeTasks("pi-1")).thenReturn(List.of());
        assertEquals("实例当前无活跃任务可重新指派", assertThrows(BusinessException.class,
                () -> service.reassign("pi-1", 9L)).getMessage());
    }

    @Test
    void reassignShouldReassignAllTasksWriteExtAndAudit() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubRunningInstance();
            when(engine.activeTasks("pi-1")).thenReturn(List.of(
                    task("task-1", 5L), task("task-2", 6L)));

            service.reassign("pi-1", 9L);

            verify(engine, times(1)).setAssignee("task-1", 9L);
            verify(engine, times(1)).setAssignee("task-2", 9L);
            // 任务扩展表回写（两任务各一次）
            verify(dsl, times(2)).update(SqlTables.WF_TASK_EXT.table());

            ArgumentCaptor<WfApprovalRecord> captor = ArgumentCaptor.forClass(WfApprovalRecord.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.WF_APPROVAL_RECORD), captor.capture()), times(2));
            assertEquals("REASSIGN", captor.getValue().getAction());
            assertEquals(9L, captor.getValue().getToUserId());
            assertEquals("pi-1", captor.getValue().getProcessInstanceId());
            assertTrue(captor.getValue().getOperationId().startsWith("reassign-"));
            assertEquals(1L, captor.getValue().getOperatorUserId());

            // 无事务上下文 → 即时推送新办理人
            verify(realtimePushService, times(1)).sendToUsers(eq(List.of(9L)),
                    eq(RealtimePushService.TYPE_TODO_REMINDER), any());
        }
    }

    @Test
    void reassignShouldDeferPushUntilAfterCommit() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubRunningInstance();
            when(engine.activeTasks("pi-1")).thenReturn(List.of(task("task-1", 5L)));
            TransactionSynchronizationManager.initSynchronization();
            try {
                service.reassign("pi-1", 9L);
                // 事务内不推送（回滚不误推）
                verify(realtimePushService, never()).sendToUsers(anyCollection(), anyString(), any());

                for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                    sync.afterCommit();
                }
                verify(realtimePushService, times(1)).sendToUsers(eq(List.of(9L)),
                        eq(RealtimePushService.TYPE_TODO_REMINDER), any());
            } finally {
                TransactionSynchronizationManager.clearSynchronization();
            }
        }
    }

    // ------------------------------------------------------------------
    // 挂起 / 恢复
    // ------------------------------------------------------------------

    @Test
    void suspendShouldRejectMissingFinishedAndAlreadySuspended() {
        when(engine.status("pi-1")).thenReturn("UNKNOWN");
        assertEquals("流程实例不存在: pi-1", assertThrows(BusinessException.class,
                () -> service.suspend("pi-1")).getMessage());

        when(engine.status("pi-1")).thenReturn("COMPLETED");
        assertEquals("流程实例已结束，无法操作", assertThrows(BusinessException.class,
                () -> service.suspend("pi-1")).getMessage());

        stubRunningInstance();
        when(engine.isInstanceSuspended("pi-1")).thenReturn(true);
        assertEquals("流程实例已处于挂起状态", assertThrows(BusinessException.class,
                () -> service.suspend("pi-1")).getMessage());
    }

    @Test
    void suspendShouldSuspendAndAuditThenResumeRejectsNotSuspended() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubRunningInstance();
            when(engine.isInstanceSuspended("pi-1")).thenReturn(false);

            service.suspend("pi-1");

            verify(engine, times(1)).suspendInstance("pi-1");
            ArgumentCaptor<WfApprovalRecord> captor = ArgumentCaptor.forClass(WfApprovalRecord.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.WF_APPROVAL_RECORD), captor.capture()));
            assertEquals("SUSPEND", captor.getValue().getAction());

            // 已挂起后恢复：未挂起拒绝分支见 resume 幂等
            when(engine.isInstanceSuspended("pi-1")).thenReturn(false);
            assertEquals("流程实例未处于挂起状态", assertThrows(BusinessException.class,
                    () -> service.resume("pi-1")).getMessage());

            when(engine.isInstanceSuspended("pi-1")).thenReturn(true);
            service.resume("pi-1");
            verify(engine, times(1)).resumeInstance("pi-1");
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.WF_APPROVAL_RECORD), captor.capture()), times(2));
            assertEquals("RESUME", captor.getValue().getAction());
        }
    }

    // ------------------------------------------------------------------
    // 跨版本迁移
    // ------------------------------------------------------------------

    @Test
    void migrateShouldRejectBlankTargetSameVersionAndMissingDefinition() {
        stubRunningInstance();
        assertEquals("目标流程定义不能为空", assertThrows(BusinessException.class,
                () -> service.migrate("pi-1", " ")).getMessage());

        when(engine.processDefinitionIdOfInstance("pi-1")).thenReturn("def-v1");
        assertEquals("目标流程定义与当前一致，无需迁移", assertThrows(BusinessException.class,
                () -> service.migrate("pi-1", "def-v1")).getMessage());

        when(engine.processDefinitionState("def-v2")).thenReturn(null);
        assertEquals("目标流程定义不存在: def-v2", assertThrows(BusinessException.class,
                () -> service.migrate("pi-1", "def-v2")).getMessage());
    }

    @Test
    void migrateShouldMigrateUpdateExtAndAuditWithTarget() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            stubRunningInstance();
            when(engine.processDefinitionIdOfInstance("pi-1")).thenReturn("def-v1");
            when(engine.processDefinitionState("def-v2")).thenReturn(
                    new WorkflowEnginePort.ProcessDefinitionState("def-v2", "leave", 2, false, "请假v2"));

            service.migrate("pi-1", "def-v2");

            verify(engine, times(1)).migrateInstance("pi-1", "def-v2");
            verify(dsl, times(1)).update(SqlTables.WF_INSTANCE_EXT.table());

            ArgumentCaptor<WfApprovalRecord> captor = ArgumentCaptor.forClass(WfApprovalRecord.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.WF_APPROVAL_RECORD), captor.capture()));
            assertEquals("MIGRATE", captor.getValue().getAction());
            assertEquals("to=def-v2", captor.getValue().getOpinion());
        }
    }
}
