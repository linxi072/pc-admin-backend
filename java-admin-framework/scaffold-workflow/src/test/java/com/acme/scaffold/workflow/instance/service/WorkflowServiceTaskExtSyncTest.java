package com.acme.scaffold.workflow.instance.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.monitor.domain.BusinessMetrics;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.DynamicMapper;
import com.acme.scaffold.mybatis.dsl.DynamicStatement;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.realtime.service.RealtimePushService;
import com.acme.scaffold.workflow.definition.service.WorkflowDesignService;
import com.acme.scaffold.workflow.engine.domain.repository.WorkflowEnginePort;
import com.acme.scaffold.workflow.instance.domain.CompleteTaskRequest;
import com.acme.scaffold.workflow.instance.domain.model.WfApprovalRecord;
import com.acme.scaffold.workflow.instance.domain.model.WfInstanceExt;
import com.acme.scaffold.workflow.instance.domain.model.WfTaskExt;
import com.acme.scaffold.workflow.support.ApprovalAction;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 任务扩展表（wf_task_ext）生命周期同步回归：
 * <ul>
 *   <li>办结后流转产生的新活跃任务补建扩展行（此前仅发起时建行）；</li>
 *   <li>会签驳回提前终止等场景下被引擎回收的兄弟任务 PENDING 行置 CANCELLED
 *       （监控待办统计按 PENDING 计数，悬挂行导致虚高）；</li>
 *   <li>认领回写 original_assignee_user_id（已办列表按 original 查询）。</li>
 * </ul>
 */
class WorkflowServiceTaskExtSyncTest {

    private static final String PI = "pi-1";
    private static final String TASK = "task-1";

    private WorkflowEnginePort engine;
    private DynamicMapper mapper;
    private SecurityContextFacade security;
    private WorkflowService service;
    private MockedStatic<SqlWriters> writers;

    @BeforeEach
    void setUp() {
        engine = mock(WorkflowEnginePort.class);
        mapper = mock(DynamicMapper.class);
        security = mock(SecurityContextFacade.class);
        service = new WorkflowService(engine, new DSLContext(mapper), security,
                mock(BusinessMetrics.class), mock(WorkflowDesignService.class),
                mock(RealtimePushService.class));
        when(security.requireCurrentPrincipal()).thenReturn(new CurrentPrincipal(
                9L, "alice", "Alice", 0L, "web", 0, Set.of(), Set.of()));
        when(engine.getTask(TASK)).thenReturn(new WorkflowEnginePort.TaskInfo(
                TASK, "exec-1", PI, "node-1", "审批", 9L, null, null));
        when(engine.status(PI)).thenReturn("FINISHED");
        writers = mockStatic(SqlWriters.class);
        writers.when(() -> SqlWriters.withTenant(any(), any()))
                .thenAnswer(inv -> inv.getArgument(1));
        writers.when(() -> SqlWriters.count(any(DSLContext.class), any(), any())).thenReturn(0L);
        writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.WF_INSTANCE_EXT),
                eq(WfInstanceExt.class), any())).thenReturn(new WfInstanceExt());
    }

    @AfterEach
    void tearDown() {
        if (writers != null) {
            writers.close();
        }
    }

    private void stubFetchTaskExt(List<WfTaskExt> allRows, List<WfTaskExt> pendingRows) {
        writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.WF_TASK_EXT),
                eq(WfTaskExt.class), any(Condition.class))).thenAnswer(inv -> {
            // 第一次调用（全量 known 集）只带 process_instance_id 条件；第二次（待回收集）含 status 条件
            Condition cond = inv.getArgument(3);
            return cond.sql().contains("status") ? pendingRows : allRows;
        });
    }

    private static WfTaskExt ext(String taskId, String status) {
        WfTaskExt e = new WfTaskExt();
        e.setTaskId(taskId);
        e.setProcessInstanceId(PI);
        e.setStatus(status);
        return e;
    }

    private void complete(ApprovalAction action) {
        service.completeTask(new CompleteTaskRequest(TASK, action, "意见", "op-" + action));
    }

    @Test
    void newlyActiveTasksShouldGetExtRows() {
        when(engine.activeTasks(PI)).thenReturn(List.of(new WorkflowEnginePort.TaskInfo(
                "task-2", "exec-2", PI, "node-2", "复核", 22L, null, null)));
        stubFetchTaskExt(List.of(ext(TASK, "COMPLETED")), List.of());

        complete(ApprovalAction.APPROVE);

        ArgumentCaptor<WfTaskExt> inserted = ArgumentCaptor.forClass(WfTaskExt.class);
        writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.WF_TASK_EXT),
                inserted.capture()), org.mockito.Mockito.atLeastOnce());
        assertTrue(inserted.getAllValues().stream()
                        .anyMatch(e -> "task-2".equals(e.getTaskId())
                                && "PENDING".equals(e.getStatus())
                                && Long.valueOf(22L).equals(e.getAssigneeUserId())),
                "新活跃节点应补建 PENDING 扩展行");
    }

    @Test
    void existingExtRowsShouldNotBeDuplicated() {
        when(engine.activeTasks(PI)).thenReturn(List.of(new WorkflowEnginePort.TaskInfo(
                "task-2", "exec-2", PI, "node-2", "复核", 22L, null, null)));
        stubFetchTaskExt(List.of(ext(TASK, "COMPLETED"), ext("task-2", "PENDING")), List.of());

        complete(ApprovalAction.APPROVE);

        writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.WF_TASK_EXT), any()),
                never());
    }

    @Test
    void cancelledSiblingRowsShouldBeMarkedCancelled() {
        // 会签驳回：引擎提前终止多实例，兄弟任务被引擎回收但扩展行残留 PENDING
        when(engine.activeTasks(PI)).thenReturn(List.of());
        stubFetchTaskExt(List.of(ext(TASK, "COMPLETED"), ext("task-sib", "PENDING")),
                List.of(ext("task-sib", "PENDING")));

        complete(ApprovalAction.REJECT);

        ArgumentCaptor<DynamicStatement> updates = ArgumentCaptor.forClass(DynamicStatement.class);
        verify(mapper, atLeastOnce()).update(updates.capture());
        assertTrue(updates.getAllValues().stream().anyMatch(s ->
                        s.rawSql().contains("wf_task_ext") && s.getBinds().contains("CANCELLED")),
                "被引擎回收的兄弟任务扩展行应置 CANCELLED");
        // 完成任务本身不应被误回收
        assertTrue(updates.getAllValues().stream()
                        .filter(s -> s.rawSql().contains("wf_task_ext")
                                && s.getBinds().contains("CANCELLED"))
                        .noneMatch(s -> s.getBinds().contains(TASK)),
                "本次办结任务不得被置 CANCELLED");
    }

    @Test
    void activeSiblingRowsShouldStayPending() {
        // 仍有活跃任务时不得误回收
        when(engine.activeTasks(PI)).thenReturn(List.of(new WorkflowEnginePort.TaskInfo(
                "task-2", "exec-2", PI, "node-2", "复核", 22L, null, null)));
        stubFetchTaskExt(List.of(ext(TASK, "COMPLETED"), ext("task-2", "PENDING")),
                List.of(ext("task-2", "PENDING")));

        complete(ApprovalAction.APPROVE);

        ArgumentCaptor<DynamicStatement> updates = ArgumentCaptor.forClass(DynamicStatement.class);
        verify(mapper, atLeastOnce()).update(updates.capture());
        assertTrue(updates.getAllValues().stream()
                        .noneMatch(s -> s.getBinds().contains("CANCELLED")),
                "活跃任务扩展行不得被置 CANCELLED");
    }

    @Test
    void claimShouldWriteOriginalAssignee() {
        when(engine.getTask("task-pool")).thenReturn(new WorkflowEnginePort.TaskInfo(
                "task-pool", "exec-p", PI, "node-p", "池化任务", null, null, null));

        service.claim("task-pool");

        ArgumentCaptor<DynamicStatement> updates = ArgumentCaptor.forClass(DynamicStatement.class);
        verify(mapper, atLeastOnce()).update(updates.capture());
        DynamicStatement claimUpdate = updates.getAllValues().stream()
                .filter(s -> s.rawSql().contains("wf_task_ext")
                        && s.rawSql().contains("original_assignee_user_id"))
                .findFirst().orElse(null);
        assertNotNull(claimUpdate, "认领须回写 original_assignee_user_id");
        long occurrences = claimUpdate.getBinds().stream()
                .filter(b -> Long.valueOf(9L).equals(b)).count();
        assertTrue(occurrences >= 2, "assignee 与 original_assignee 均应为认领人");
    }

    @Test
    void approvalRecordStillWritten() {
        when(engine.activeTasks(PI)).thenReturn(List.of());
        stubFetchTaskExt(List.of(), List.of());

        complete(ApprovalAction.APPROVE);

        ArgumentCaptor<WfApprovalRecord> record = ArgumentCaptor.forClass(WfApprovalRecord.class);
        writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                eq(SqlTables.WF_APPROVAL_RECORD), record.capture()));
        assertEquals("APPROVE", record.getValue().getAction());
    }
}
