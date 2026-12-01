package com.acme.scaffold.workflow.instance.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** 流程实例终态判定规则回归：终态只由最近一次审批动作决定，历史 REJECT 不影响最终通过。 */
class InstanceTerminalRulesTest {

    @Test
    void latestRejectShouldBeRejected() {
        assertEquals("REJECTED", InstanceTerminalRules.terminalStatus("REJECT"));
    }

    @Test
    void latestApproveShouldBeApproved() {
        assertEquals("APPROVED", InstanceTerminalRules.terminalStatus("APPROVE"));
    }

    @Test
    void noApprovalRecordShouldFallbackToApproved() {
        assertEquals("APPROVED", InstanceTerminalRules.terminalStatus(null));
    }

    @Test
    void nonApprovalActionsShouldNotReject() {
        // TRANSFER/DELEGATE 等过程记录不可作为终态依据
        assertEquals("APPROVED", InstanceTerminalRules.terminalStatus("TRANSFER"));
        assertEquals("APPROVED", InstanceTerminalRules.terminalStatus(""));
    }
}
