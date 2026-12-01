package com.acme.scaffold.workflow.instance.domain.rule;

/**
 * 流程实例终态判定规则（纯函数）。
 *
 * <p>引擎侧 {@code status()} 只能区分 RUNNING / FINISHED，无法区分「通过结束」与「驳回结束」；
 * 业务扩展表的历史 REJECT 记录也不能作为依据——驳回重审（REJECT 后流程回环到前置节点，
 * 同一实例继续审批）最终通过的实例会残留历史 REJECT 记录，若以「存在 REJECT 记录」判定，
 * 会把最终通过的实例误标为 REJECTED。唯一可靠的依据是<b>最近一次审批动作</b>：
 * 实例结束前最后一次 APPROVE/REJECT 动作是 REJECT 即驳回结束，否则视为通过。</p>
 */
public final class InstanceTerminalRules {

    private InstanceTerminalRules() {
    }

    /**
     * 最近一次审批动作 → 实例终态。
     *
     * @param latestApprovalAction 最近一次 APPROVE/REJECT 审批动作；无记录（历史数据）为 null
     * @return REJECTED（最近动作为 REJECT）或 APPROVED（最近动作为 APPROVE / 无审批记录）
     */
    public static String terminalStatus(String latestApprovalAction) {
        return "REJECT".equals(latestApprovalAction) ? "REJECTED" : "APPROVED";
    }
}
