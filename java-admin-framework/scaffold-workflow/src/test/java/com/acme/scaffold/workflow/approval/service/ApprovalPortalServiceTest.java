package com.acme.scaffold.workflow.approval.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.workflow.definition.dto.design.WorkflowDesignView;
import com.acme.scaffold.workflow.definition.service.WorkflowDesignService;
import com.acme.scaffold.workflow.instance.domain.InstanceDetailView;
import com.acme.scaffold.workflow.instance.domain.InstanceView;
import com.acme.scaffold.workflow.instance.domain.TaskView;
import com.acme.scaffold.workflow.instance.service.WorkflowService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 审批中心门户应用服务回归（薄编排层）：首页统计四口径聚合（待办/已办/我发起/可发起）、
 * 可发起列表仅含 PUBLISHED 定义、查询方法逐一直通委托。依赖服务经 mock，零持久层。
 */
class ApprovalPortalServiceTest {

    private WorkflowService workflowService;
    private WorkflowDesignService designService;
    private ApprovalPortalService service;

    @BeforeEach
    void setUp() {
        workflowService = mock(WorkflowService.class);
        designService = mock(WorkflowDesignService.class);
        service = new ApprovalPortalService(workflowService, designService);
    }

    private static WorkflowDesignView design(long id, String status) {
        return new WorkflowDesignView(id, "leave", "请假", null, status, 1,
                null, null, null, null, null, null, null, null, null);
    }

    @Test
    void startableShouldOnlyContainPublishedDefinitions() {
        when(designService.list()).thenReturn(List.of(
                design(1, "PUBLISHED"), design(2, "DRAFT"), design(3, "PUBLISHED")));

        List<WorkflowDesignView> startable = service.startable();

        assertEquals(2, startable.size());
        assertEquals("PUBLISHED", startable.get(0).status());
        assertEquals("PUBLISHED", startable.get(1).status());
        verify(designService).list();
    }

    @Test
    void dashboardShouldAggregateFourCounters() {
        List<TaskView> todo = List.of(new TaskView("t1", "pi-1", "act", "审批",
                "RUNNING", null, null, null, null));
        List<TaskView> done = List.of();
        List<InstanceView> mine = List.of(
                new InstanceView("pi-1", "leave", "b-1", "请假", "RUNNING", null, null));
        when(workflowService.myTasks()).thenReturn(todo);
        when(workflowService.myDoneTasks()).thenReturn(done);
        when(workflowService.myInstances()).thenReturn(mine);
        when(designService.list()).thenReturn(List.of(design(1, "PUBLISHED"), design(2, "DRAFT")));

        var view = service.dashboard();

        assertEquals(1, view.stats().todoCount());
        assertEquals(0, view.stats().doneCount());
        assertEquals(1, view.stats().instanceCount());
        assertEquals(1, view.stats().startableCount());
        assertEquals(todo, view.todoTasks());
        assertEquals(done, view.doneTasks());
        assertEquals(mine, view.myInstances());
        assertEquals(1, view.startable().size());
    }

    @Test
    void detailAndListQueriesShouldDelegate() {
        var detail = mock(InstanceDetailView.class);
        when(workflowService.detail("pi-1")).thenReturn(detail);
        assertEquals(detail, service.detail("pi-1"));

        List<TaskView> todo = List.of();
        when(workflowService.myTasks()).thenReturn(todo);
        assertEquals(todo, service.todo());
    }
}
