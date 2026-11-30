package com.acme.scaffold.workflow.definition.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowEdgeView;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowNodeView;
import com.acme.scaffold.workflow.support.WorkflowNodeType;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** BPMN 编译器回归：设计图 → 合法 BPMN XML 的节点映射、驳回网关插入与条件/默认流。 */
class BpmnWorkflowBuilderTest {

    private static WorkflowNodeView node(String id, WorkflowNodeType type) {
        return new WorkflowNodeView(id, type, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static WorkflowNodeView approval(String id, String rejectPolicy, String rejectTarget) {
        return new WorkflowNodeView(id, WorkflowNodeType.APPROVAL, id + "-审批",
                null, null, "USER", "1,2", null, null, null, rejectPolicy, rejectTarget, null, null);
    }

    private static WorkflowNodeView ratioApproval(String id, BigDecimal ratio) {
        return new WorkflowNodeView(id, WorkflowNodeType.APPROVAL, null,
                "RATIO", ratio, "USER", "1", null, null, null, null, null, null, null);
    }

    private static WorkflowEdgeView edge(String id, String src, String tgt) {
        return new WorkflowEdgeView(id, src, tgt, null, null);
    }

    private static WorkflowEdgeView conditional(String id, String src, String tgt, String condition) {
        return new WorkflowEdgeView(id, src, tgt, condition, null);
    }

    private static WorkflowEdgeView defaultEdge(String id, String src, String tgt) {
        return new WorkflowEdgeView(id, src, tgt, null, Boolean.TRUE);
    }

    @Test
    void serviceAndCcTasksShouldMapToDelegates() {
        String xml = BpmnWorkflowBuilder.build("simple_flow", "简单流程",
                List.of(node("s", WorkflowNodeType.START), node("w", WorkflowNodeType.SERVICE),
                        node("c", WorkflowNodeType.CC), node("e", WorkflowNodeType.END)),
                List.of(edge("f1", "s", "w"), edge("f2", "w", "c"), edge("f3", "c", "e")));
        assertTrue(xml.contains("startEvent"), "START → startEvent（固定 id start）");
        assertTrue(xml.contains("serviceTask"), "SERVICE/CC → serviceTask");
        assertTrue(xml.contains("GenericStepDelegate"), "SERVICE 绑定步骤执行委托");
        assertTrue(xml.contains("CcStepDelegate"), "CC 绑定抄送委托");
        assertTrue(xml.contains("endEvent"));
        assertTrue(xml.contains("flow_f1") && xml.contains("flow_f3"), "flow id 取自设计边 id");
        assertFalse(xml.contains("exclusiveGateway"), "无分支图不产生网关");
        assertFalse(xml.contains("_rejectgw"), "无驳回策略不产生驳回判定网关");
    }

    @Test
    void approvalShouldCarryMultiInstanceWithoutRejectGatewayByDefault() {
        String xml = BpmnWorkflowBuilder.build("approval_flow", "审批流程",
                List.of(node("s", WorkflowNodeType.START), approval("a", null, null),
                        node("e", WorkflowNodeType.END)),
                List.of(edge("f1", "s", "a"), edge("f2", "a", "e")));
        assertTrue(xml.contains("userTask"));
        assertTrue(xml.contains("multiInstanceLoopCharacteristics"), "审批节点为多实例（会签/或签）");
        assertTrue(xml.contains("node_a_assignees") && xml.contains("node_a_assignee"),
                "受让人由发起时注入的变量驱动");
        assertTrue(xml.contains("node_a_threshold"),
                "完成条件以阈值变量表达（>= 在 XML 中转义，仅锚定变量名）");
        assertFalse(xml.contains("a_rejectgw"), "rejectPolicy 缺省 NONE 不插驳回网关");
    }

    @Test
    void rejectPolicyPreviousShouldInsertGatewayWithCondition() {
        // a 为首个审批（无上一审批，驳回落到统一驳回终点）；b 的上一审批为 a
        String xml = BpmnWorkflowBuilder.build("reject_flow", "驳回流程",
                List.of(node("s", WorkflowNodeType.START), approval("a", "PREVIOUS", null),
                        approval("b", null, null), node("e", WorkflowNodeType.END)),
                List.of(edge("f1", "s", "a"), edge("f2", "a", "b"), edge("f3", "b", "e")));
        assertTrue(xml.contains("exclusiveGateway") && xml.contains("a_rejectgw"),
                "带驳回策略的审批节点自动插入驳回判定网关");
        assertTrue(xml.contains("rejected_a == true"), "驳回流转由网关条件边承担");
        assertTrue(xml.contains("rejectedEnd"), "无上一审批时驳回落到统一驳回终点");
        assertFalse(xml.contains("b_rejectgw"), "未配置驳回策略的审批节点不插网关");
    }

    @Test
    void rejectTargetsShouldFollowPolicy() {
        // END 策略 → 统一驳回终点
        String xmlEnd = BpmnWorkflowBuilder.build("reject_end", "驳回至结束",
                List.of(node("s", WorkflowNodeType.START), approval("a", "END", null),
                        node("e", WorkflowNodeType.END)),
                List.of(edge("f1", "s", "a"), edge("f2", "a", "e")));
        assertTrue(xmlEnd.contains("rejectedEnd"));
        // SPECIFIC 策略 → 指定节点
        String xmlSpecific = BpmnWorkflowBuilder.build("reject_specific", "驳回至指定",
                List.of(node("s", WorkflowNodeType.START), approval("a", "SPECIFIC", "e2"),
                        node("e", WorkflowNodeType.END), node("e2", WorkflowNodeType.END)),
                List.of(edge("f1", "s", "a"), edge("f2", "a", "e")));
        assertTrue(xmlSpecific.contains("e2"), "SPECIFIC 驳回流向指定节点");
        // SPECIFIC 指向发起节点视为非法配置，回落统一驳回终点
        String xmlFallback = BpmnWorkflowBuilder.build("reject_fallback", "驳回回落",
                List.of(node("s", WorkflowNodeType.START), approval("a", "SPECIFIC", "s"),
                        node("e", WorkflowNodeType.END)),
                List.of(edge("f1", "s", "a"), edge("f2", "a", "e")));
        assertTrue(xmlFallback.contains("rejectedEnd"));
    }

    @Test
    void gatewayShouldCarryConditionsAndDefaultFlow() {
        String xml = BpmnWorkflowBuilder.build("gateway_flow", "条件分支",
                List.of(node("s", WorkflowNodeType.START), node("g", WorkflowNodeType.GATEWAY),
                        node("e", WorkflowNodeType.END), node("e2", WorkflowNodeType.END)),
                List.of(edge("f1", "s", "g"),
                        conditional("f2", "g", "e", "amount > 100"),
                        defaultEdge("f3", "g", "e2")));
        assertTrue(xml.contains("exclusiveGateway"));
        // 设计边存裸表达式，构建器统一包裹 ${...}
        assertTrue(xml.contains("${amount > 100}"), "设计边裸表达式经 ${} 包裹");
        assertTrue(xml.contains("default=\"flow_f3\""), "默认边写为网关 defaultFlow 属性");
    }

    @Test
    void ratioApprovalShouldRenderThresholdVariable() {
        String xml = BpmnWorkflowBuilder.build("ratio_flow", "比例会签",
                List.of(node("s", WorkflowNodeType.START),
                        ratioApproval("a", new BigDecimal("0.5")),
                        node("e", WorkflowNodeType.END)),
                List.of(edge("f1", "s", "a"), edge("f2", "a", "e")));
        assertTrue(xml.contains("node_a_threshold"), "比例会签经阈值变量实现");
    }

    @Test
    void invalidGraphShouldPropagateValidatorError() {
        assertEquals("至少包含一个节点", assertThrows(BusinessException.class,
                () -> BpmnWorkflowBuilder.build("k", "名", List.of(), List.of())).getMessage(),
                "构建前先经结构校验，非法图直接 400");
    }
}
