package com.acme.scaffold.workflow.instance.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.common.idempotency.Idempotent;
import com.acme.scaffold.monitor.domain.BusinessMetrics;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.realtime.service.RealtimePushService;
import com.acme.scaffold.workflow.definition.service.WorkflowDesignService;
import com.acme.scaffold.workflow.engine.domain.repository.WorkflowEnginePort;
import com.acme.scaffold.workflow.instance.domain.StartProcessRequest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 流程发起双重守卫回归：
 * <ul>
 *   <li>业务层：同业务单据已存在进行中实例 → 409，不再创建第二个并行实例；</li>
 *   <li>传输层：start 标注 @Idempotent（同键重放，无键放行保持原语义）。</li>
 * </ul>
 */
class WorkflowServiceStartGuardTest {

    private static final StartProcessRequest REQUEST = new StartProcessRequest(
            "leaveApproval", "leave", "doc-1", "请假审批", null, null, null, Map.of());

    private WorkflowEnginePort engine;
    private SecurityContextFacade security;
    private WorkflowDesignService designService;
    private WorkflowService service;
    private MockedStatic<SqlWriters> writers;

    @BeforeEach
    void setUp() {
        engine = mock(WorkflowEnginePort.class);
        security = mock(SecurityContextFacade.class);
        designService = mock(WorkflowDesignService.class);
        service = new WorkflowService(engine, mock(DSLContext.class), security,
                mock(BusinessMetrics.class), designService, mock(RealtimePushService.class));
        when(security.requireCurrentPrincipal()).thenReturn(new CurrentPrincipal(
                9L, "alice", "Alice", 0L, "web", 0, Set.of(), Set.of()));
        writers = mockStatic(SqlWriters.class);
        writers.when(() -> SqlWriters.withTenant(any(), any()))
                .thenAnswer(inv -> inv.getArgument(1));
        writers.when(() -> SqlWriters.insert(any(DSLContext.class), any(), any()))
                .thenAnswer(inv -> null);
    }

    @AfterEach
    void tearDown() {
        if (writers != null) {
            writers.close();
        }
    }

    @Test
    void activeInstanceForSameBusinessShouldConflict() {
        writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.WF_INSTANCE_EXT),
                any())).thenReturn(1L);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.start(REQUEST));

        assertEquals("该业务单据已存在进行中的审批流程，请勿重复发起", ex.getMessage());
        verify(engine, org.mockito.Mockito.never()).start(any(), any(), any(), any(), any(), any());
    }

    @Test
    void noActiveInstanceShouldProceed() {
        writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.WF_INSTANCE_EXT),
                any())).thenReturn(0L);
        when(designService.getPublished("leaveApproval")).thenReturn(null);
        when(engine.start(eq("leaveApproval"), eq("doc-1"), eq("请假审批"), eq(9L), eq(0L), any()))
                .thenReturn(new WorkflowEnginePort.StartedInstance("pi-new", "def-1"));
        when(engine.activeTasks("pi-new")).thenReturn(List.of());

        String pid = service.start(REQUEST);

        assertEquals("pi-new", pid);
        writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.WF_INSTANCE_EXT),
                any(com.acme.scaffold.workflow.instance.domain.model.WfInstanceExt.class)));
    }

    @Test
    void terminatedInstanceShouldNotBlockRestart() {
        // count 只统计 RUNNING；APPROVED/REJECTED 终态实例不会计入（守卫条件由 count 查询表达，
        // 这里以 count=0 表达「无进行中实例」，验证可重新发起）
        writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.WF_INSTANCE_EXT),
                any())).thenReturn(0L);
        when(designService.getPublished("leaveApproval")).thenReturn(null);
        when(engine.start(eq("leaveApproval"), eq("doc-1"), eq("请假审批"), eq(9L), eq(0L), any()))
                .thenReturn(new WorkflowEnginePort.StartedInstance("pi-restart", "def-1"));
        when(engine.activeTasks("pi-restart")).thenReturn(List.of());

        assertEquals("pi-restart", service.start(REQUEST));
    }

    @Test
    void startShouldCarryIdempotentAnnotation() throws Exception {
        assertTrue(WorkflowService.class.getDeclaredMethod("start", StartProcessRequest.class)
                .isAnnotationPresent(Idempotent.class), "start 须标注 @Idempotent 支持同键重放");
    }
}
