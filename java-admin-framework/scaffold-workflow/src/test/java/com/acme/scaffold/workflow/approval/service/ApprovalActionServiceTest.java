package com.acme.scaffold.workflow.approval.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowDesignView;
import com.acme.scaffold.workflow.instance.service.WorkflowService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 审批中心动作门面回归：发起仅限门户「已发布（PUBLISHED）」流程（含空数据兜底与
 * 门面自行守门）、TRANSFER 不得混入审批动作（直达 complete 会被当作普通通过的
 * 静默业务语义错误）、各动作参数前置校验与委托编排。
 */
class ApprovalActionServiceTest {

    private ApprovalPortalService portalService;
    private WorkflowService workflowService;
    private ApprovalActionService actionService;

    @BeforeEach
    void setUp() {
        portalService = mock(ApprovalPortalService.class);
        workflowService = mock(WorkflowService.class);
        actionService = new ApprovalActionService(portalService, workflowService);
    }

    private static WorkflowDesignView design(Long id, String processKey, String status) {
        return new WorkflowDesignView(id, processKey, "流程" + id, null, status,
                1, null, List.of(), List.of(), null, null, null, null, null, null);
    }

    private static com.acme.scaffold.workflow.instance.domain.StartProcessRequest startRequest(
            String processKey, String businessType, String businessId, String title) {
        return new com.acme.scaffold.workflow.instance.domain.StartProcessRequest(
                processKey, businessType, businessId, title, List.of(), null, null, java.util.Map.of());
    }

    private static com.acme.scaffold.workflow.instance.domain.CompleteTaskRequest completeRequest(
            String taskId, String operationId, com.acme.scaffold.workflow.support.ApprovalAction action) {
        return new com.acme.scaffold.workflow.instance.domain.CompleteTaskRequest(
                taskId, action, "同意", operationId);
    }

    // ------------------------------------------------------------------
    // 发起：PUBLISHED 守门
    // ------------------------------------------------------------------

    @Test
    void startShouldRequireProcessKeyFirst() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> actionService.start(startRequest(" ", "leave", "BIZ-1", "请假")));
        assertEquals("流程 Key不能为空", ex.getMessage());
    }

    @Test
    void startShouldRequireBusinessFieldsInOrder() {
        assertEquals("业务类型不能为空", assertThrows(BusinessException.class,
                () -> actionService.start(startRequest("leave", " ", "BIZ-1", "请假"))).getMessage());
        assertEquals("业务 ID不能为空", assertThrows(BusinessException.class,
                () -> actionService.start(startRequest("leave", "leave", " ", "请假"))).getMessage());
        assertEquals("流程标题不能为空", assertThrows(BusinessException.class,
                () -> actionService.start(startRequest("leave", "leave", "BIZ-1", " "))).
                getMessage());
    }

    @Test
    void startWithNoPublishedDesignShouldFallBackGracefully() {
        when(portalService.startable()).thenReturn(List.of());

        actionService.start(startRequest("leave", "leave", "BIZ-1", "请假"));

        // 空环境兜底：委托遗留变量契约，避免审批工作台完全不可用
        verify(workflowService).start(any(com.acme.scaffold.workflow.instance.domain.StartProcessRequest.class));
    }

    @Test
    void startWithUnknownProcessKeyShouldBeRejected() {
        when(portalService.startable()).thenReturn(List.of(design(1L, "leave", "PUBLISHED")));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> actionService.start(startRequest("expense", "expense", "BIZ-2", "报销")));
        assertEquals("流程未发布或不可从审批中心发起: expense", ex.getMessage());
        verify(workflowService, never()).start(any());
    }

    @Test
    void startWithDraftDesignOfSameKeyShouldBeRejectedByFacadeGate() {
        // 门户聚合层理论上已过滤，但写入口须自行守门：同名设计非 PUBLISHED 状态不得发起
        when(portalService.startable()).thenReturn(List.of(design(1L, "leave", "DRAFT")));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> actionService.start(startRequest("leave", "leave", "BIZ-1", "请假")));
        assertEquals("流程未发布或不可从审批中心发起: leave", ex.getMessage());
        verify(workflowService, never()).start(any());
    }

    @Test
    void startWithPublishedDesignShouldDelegate() {
        when(portalService.startable()).thenReturn(List.of(design(1L, "leave", "PUBLISHED")));

        actionService.start(startRequest("leave", "leave", "BIZ-1", "请假"));

        verify(workflowService).start(any(com.acme.scaffold.workflow.instance.domain.StartProcessRequest.class));
    }

    // ------------------------------------------------------------------
    // 审批：TRANSFER 语义拦截
    // ------------------------------------------------------------------

    @Test
    void approveShouldRequireTaskIdAndOperationId() {
        assertEquals("任务 ID不能为空", assertThrows(BusinessException.class,
                () -> actionService.approve(completeRequest(" ", "op-1",
                        com.acme.scaffold.workflow.support.ApprovalAction.APPROVE))).getMessage());
        assertEquals("operationId不能为空", assertThrows(BusinessException.class,
                () -> actionService.approve(completeRequest("task-1", " ",
                        com.acme.scaffold.workflow.support.ApprovalAction.APPROVE))).getMessage());
    }

    @Test
    void approveShouldRequireAction() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> actionService.approve(completeRequest("task-1", "op-1", null)));
        assertEquals("审批动作不能为空", ex.getMessage());
        verify(workflowService, never()).completeTask(any());
    }

    @Test
    void transferActionMustNotPassThroughAsApproval() {
        // TRANSFER 直达 complete 会被引擎当作普通通过——门面必须显式拦截并指路转办端点
        BusinessException ex = assertThrows(BusinessException.class,
                () -> actionService.approve(completeRequest("task-1", "op-1",
                        com.acme.scaffold.workflow.support.ApprovalAction.TRANSFER)));
        assertEquals("转办请使用 /api/approval/actions/transfer，不能作为审批动作提交", ex.getMessage());
        verify(workflowService, never()).completeTask(any());
    }

    @Test
    void approveAndRejectShouldDelegateToCompleteTask() {
        actionService.approve(completeRequest("task-1", "op-1",
                com.acme.scaffold.workflow.support.ApprovalAction.APPROVE));
        actionService.approve(completeRequest("task-2", "op-2",
                com.acme.scaffold.workflow.support.ApprovalAction.REJECT));

        verify(workflowService).completeTask(completeRequest("task-1", "op-1",
                com.acme.scaffold.workflow.support.ApprovalAction.APPROVE));
        verify(workflowService).completeTask(completeRequest("task-2", "op-2",
                com.acme.scaffold.workflow.support.ApprovalAction.REJECT));
    }

    // ------------------------------------------------------------------
    // 转办 / 委派 / 办结委派 / 认领
    // ------------------------------------------------------------------

    @Test
    void transferShouldRequireTargetUser() {
        assertEquals("任务 ID不能为空", assertThrows(BusinessException.class,
                () -> actionService.transfer(new com.acme.scaffold.workflow.instance.domain.
                        TransferTaskRequest(" ", 2L, null, "op-1"))).getMessage());
        assertEquals("转办目标用户不能为空", assertThrows(BusinessException.class,
                () -> actionService.transfer(new com.acme.scaffold.workflow.instance.domain.
                        TransferTaskRequest("task-1", null, null, "op-1"))).getMessage());
    }

    @Test
    void transferValidShouldDelegate() {
        com.acme.scaffold.workflow.instance.domain.TransferTaskRequest request =
                new com.acme.scaffold.workflow.instance.domain.TransferTaskRequest("task-1", 2L, null, "op-1");

        actionService.transfer(request);

        verify(workflowService).transfer(request);
    }

    @Test
    void delegateShouldRequireTargetUser() {
        assertEquals("委派目标用户不能为空", assertThrows(BusinessException.class,
                () -> actionService.delegate(new com.acme.scaffold.workflow.instance.domain.
                        DelegateTaskRequest("task-1", null, null, "op-1"))).getMessage());
    }

    @Test
    void delegateValidShouldDelegate() {
        com.acme.scaffold.workflow.instance.domain.DelegateTaskRequest request =
                new com.acme.scaffold.workflow.instance.domain.DelegateTaskRequest("task-1", 2L, null, "op-1");

        actionService.delegate(request);

        verify(workflowService).delegate(request);
    }

    @Test
    void resolveDelegateShouldRequireParamsAndDelegate() {
        assertEquals("任务 ID不能为空", assertThrows(BusinessException.class,
                () -> actionService.resolveDelegate(new com.acme.scaffold.workflow.instance.domain.
                        ResolveDelegateRequest(" ", null, "op-1"))).getMessage());

        com.acme.scaffold.workflow.instance.domain.ResolveDelegateRequest request =
                new com.acme.scaffold.workflow.instance.domain.ResolveDelegateRequest("task-1", null, "op-1");
        actionService.resolveDelegate(request);
        verify(workflowService).resolveDelegate(request);
    }

    @Test
    void claimShouldRequireTaskIdAndDelegate() {
        assertEquals("任务 ID不能为空", assertThrows(BusinessException.class,
                () -> actionService.claim(" ")).getMessage());

        actionService.claim("task-1");
        verify(workflowService).claim("task-1");
    }
}
