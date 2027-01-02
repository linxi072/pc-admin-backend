package com.acme.scaffold.workflow.instance.application;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 审批目标用户租户归属判定的纯函数回归。 */
class WorkflowServiceTenantCheckTest {

    @Test
    void detectsForeignUsersAmongTargets() {
        assertFalse(WorkflowService.hasForeignUsers(null, List.of(1L, 2L)));
        assertFalse(WorkflowService.hasForeignUsers(List.of(), List.of(1L, 2L)));
        assertFalse(WorkflowService.hasForeignUsers(List.of(1L, 2L), List.of(2L, 1L, 3L)));
        assertTrue(WorkflowService.hasForeignUsers(List.of(1L, 9L), List.of(1L, 2L)));
        assertTrue(WorkflowService.hasForeignUsers(List.of(9L), null));
        assertFalse(WorkflowService.hasForeignUsers(Arrays.asList((Long) null), List.of(1L)));
    }
}
