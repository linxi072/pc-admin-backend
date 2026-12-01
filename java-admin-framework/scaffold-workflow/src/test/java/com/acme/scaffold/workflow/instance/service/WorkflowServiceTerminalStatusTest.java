package com.acme.scaffold.workflow.instance.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.monitor.domain.BusinessMetrics;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.DynamicMapper;
import com.acme.scaffold.mybatis.dsl.DynamicStatement;
import com.acme.scaffold.mybatis.dsl.OrderField;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.realtime.service.RealtimePushService;
import com.acme.scaffold.workflow.definition.service.WorkflowDesignService;
import com.acme.scaffold.workflow.engine.domain.repository.WorkflowEnginePort;
import com.acme.scaffold.workflow.instance.domain.CompleteTaskRequest;
import com.acme.scaffold.workflow.instance.domain.model.WfApprovalRecord;
import com.acme.scaffold.workflow.instance.domain.model.WfInstanceExt;
import com.acme.scaffold.workflow.support.ApprovalAction;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 流程实例终态判定回归：终态由「最近一次 APPROVE/REJECT 审批动作」决定——
 * 驳回重审（同实例回环续审）最终通过时不得被历史 REJECT 记录误标 REJECTED。
 */
class WorkflowServiceTerminalStatusTest {

    private static final String PI = "pi-1";
    private static final String TASK = "task-1";

    private WorkflowEnginePort engine;
    private DynamicMapper mapper;
    private SecurityContextFacade security;
    private WorkflowService service;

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
                TASK, "exec-1", PI, "activity-1", "审批", 9L, null, null));
        when(engine.status(PI)).thenReturn("FINISHED");
    }

    @Test
    void resubmitThenApprovedShouldNotBeMisleadingByHistoricalReject() {
        WfApprovalRecord latest = record("APPROVE");
        assertTerminal(List.of(latest), "APPROVED", ApprovalAction.APPROVE);
    }

    @Test
    void endedByRejectShouldBeRejected() {
        WfApprovalRecord latest = record("REJECT");
        assertTerminal(List.of(latest), "REJECTED", ApprovalAction.REJECT);
    }

    @Test
    void noApprovalRecordShouldFallbackToApproved() {
        assertTerminal(List.of(), "APPROVED", ApprovalAction.APPROVE);
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private static WfApprovalRecord record(String action) {
        WfApprovalRecord r = new WfApprovalRecord();
        r.setId(42L);
        r.setProcessInstanceId(PI);
        r.setTaskId(TASK);
        r.setAction(action);
        return r;
    }

    private void assertTerminal(List<WfApprovalRecord> latestRecords, String expectedStatus,
                                ApprovalAction action) {
        WfInstanceExt ext = new WfInstanceExt();
        ext.setProcessInstanceId(PI);
        ext.setStatus("RUNNING");

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.WF_APPROVAL_RECORD),
                    any())).thenReturn(0L);
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), any(), any()))
                    .thenAnswer(inv -> null);
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.WF_INSTANCE_EXT),
                    eq(WfInstanceExt.class), any())).thenReturn(ext);
            writers.when(() -> SqlWriters.fetchTop(any(DSLContext.class),
                    eq(SqlTables.WF_APPROVAL_RECORD), eq(WfApprovalRecord.class), any(), eq(1),
                    any(OrderField[].class))).thenReturn(latestRecords);

            service.completeTask(new CompleteTaskRequest(TASK, action, "意见", "op-1"));

            // mapper.update 两次：markTaskCompleted（wf_task_ext）+ 实例扩展表终态回写
            ArgumentCaptor<DynamicStatement> captor = ArgumentCaptor.forClass(DynamicStatement.class);
            org.mockito.Mockito.verify(mapper, org.mockito.Mockito.atLeastOnce())
                    .update(captor.capture());
            DynamicStatement last = captor.getValue();
            assertTrue(last.rawSql().contains("wf_instance_ext"),
                    "最后一次更新应是实例扩展表：" + last.rawSql());
            assertTrue(last.getBinds().contains(expectedStatus),
                    "终态应回写 " + expectedStatus + "，实际 binds=" + last.getBinds());
            assertEquals(1, last.getBinds().stream()
                    .filter(b -> "APPROVED".equals(b) || "REJECTED".equals(b)).count());
        }
    }
}
