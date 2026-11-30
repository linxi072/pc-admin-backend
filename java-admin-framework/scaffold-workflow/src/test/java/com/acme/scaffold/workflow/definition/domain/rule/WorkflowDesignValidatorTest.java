package com.acme.scaffold.workflow.definition.domain.rule;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowEdgeView;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowNodeView;
import com.acme.scaffold.workflow.support.WorkflowNodeType;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 工作流设计图结构校验回归：发布前保证 BPMN 合法、可部署、可流转到底。 */
class WorkflowDesignValidatorTest {

    private static WorkflowNodeView node(String id, WorkflowNodeType type) {
        return new WorkflowNodeView(id, type, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static WorkflowNodeView approval(String id, String mode, String assigneeType,
                                             String expression, BigDecimal ratio, String rejectPolicy) {
        return new WorkflowNodeView(id, WorkflowNodeType.APPROVAL, id + "-审批",
                mode, ratio, assigneeType, expression, null, null, null, rejectPolicy, null, null, null);
    }

    private static WorkflowNodeView defaultApproval(String id) {
        return approval(id, null, "USER", "1,2", null, null);
    }

    private static WorkflowEdgeView edge(String src, String tgt) {
        return new WorkflowEdgeView(src + "->" + tgt, src, tgt, null, null);
    }

    private static WorkflowEdgeView conditionalEdge(String src, String tgt, String condition) {
        return new WorkflowEdgeView(src + "->" + tgt, src, tgt, condition, null);
    }

    private static WorkflowEdgeView defaultEdge(String src, String tgt) {
        return new WorkflowEdgeView(src + "->" + tgt, src, tgt, null, Boolean.TRUE);
    }

    private static List<WorkflowNodeView> linearGraph() {
        return List.of(node("s", WorkflowNodeType.START), defaultApproval("a"),
                node("e", WorkflowNodeType.END));
    }

    private static List<WorkflowEdgeView> linearEdges() {
        return List.of(edge("s", "a"), edge("a", "e"));
    }

    @Test
    void validLinearGraphShouldPass() {
        assertDoesNotThrow(() -> WorkflowDesignValidator.validate(
                "leave_apply", "请假审批", linearGraph(), linearEdges()));
    }

    @Test
    void processKeyShouldBeIdentifierLike() {
        assertEquals("流程 key 不能为空", errorOf(() -> WorkflowDesignValidator.validate(
                " ", "名", linearGraph(), linearEdges())));
        assertEquals("流程 key 需以字母开头且仅含字母/数字/下划线", errorOf(() ->
                WorkflowDesignValidator.validate("1abc", "名", linearGraph(), linearEdges())));
        assertEquals("流程 key 需以字母开头且仅含字母/数字/下划线", errorOf(() ->
                WorkflowDesignValidator.validate("a-b", "名", linearGraph(), linearEdges())));
    }

    @Test
    void graphMustContainStartEndAndNonNullEdges() {
        assertEquals("至少包含一个节点", errorOf(() -> WorkflowDesignValidator.validate(
                "k", "名", List.of(), linearEdges())));
        assertEquals("连线不能为 null", errorOf(() -> WorkflowDesignValidator.validate(
                "k", "名", linearGraph(), null)));
        assertEquals("必须且只能有一个发起(START)节点", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(defaultApproval("a"), node("e", WorkflowNodeType.END)),
                        List.of(edge("a", "e")))));
        assertEquals("至少需有一个结束(END)节点", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START), defaultApproval("a")),
                        List.of(edge("s", "a")))));
    }

    @Test
    void nodeIdsMustBeUniqueAndIdentifierLike() {
        assertEquals("节点 id 需以字母开头且仅含字母/数字/下划线: 1x", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START),
                                new WorkflowNodeView("1x", WorkflowNodeType.APPROVAL, "x",
                                        null, null, "USER", "1", null, null, null, null, null, null, null),
                                node("e", WorkflowNodeType.END)),
                        List.of(edge("s", "1x"), edge("1x", "e")))));
        assertEquals("节点 id 重复: a", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START), defaultApproval("a"),
                                defaultApproval("a"), node("e", WorkflowNodeType.END)),
                        List.of(edge("s", "a"), edge("a", "e")))));
    }

    @Test
    void approvalConfigShouldBeWhitelisted() {
        List<WorkflowNodeView> nodes = List.of(node("s", WorkflowNodeType.START),
                approval("a", "UNANIMOUS", "USER", "1", null, null), node("e", WorkflowNodeType.END));
        assertEquals("审批节点 a 的审批模式非法: UNANIMOUS", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名", nodes, linearEdges())));

        assertEquals("审批节点 a 的通过比例需介于 (0,1]", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START),
                                approval("a", "RATIO", "USER", "1", BigDecimal.ZERO, null),
                                node("e", WorkflowNodeType.END)), linearEdges())));

        assertEquals("审批节点 a 的受让人类型非法: GROUP", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START),
                                approval("a", null, "GROUP", "r1", null, null),
                                node("e", WorkflowNodeType.END)), linearEdges())));

        assertEquals("审批节点 a 指定人员(USER)时必填受让人表达式（逗号分隔的用户ID）", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START),
                                approval("a", null, "USER", "  ", null, null),
                                node("e", WorkflowNodeType.END)), linearEdges())));

        assertEquals("审批节点 a 的驳回策略非法: ROLLBACK", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START),
                                approval("a", null, "ROLE", "r1", null, "ROLLBACK"),
                                node("e", WorkflowNodeType.END)), linearEdges())));
    }

    @Test
    void edgesMustReferenceExistingNodesAndEndCannotFanOut() {
        assertEquals("连线引用了不存在的节点: s -> ghost", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名", linearGraph(),
                        List.of(edge("s", "ghost"), edge("ghost", "e")))));
        assertEquals("结束节点不能有出边: e", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名", linearGraph(),
                        List.of(edge("s", "a"), edge("a", "e"), edge("e", "a")))));
    }

    @Test
    void nonBranchNodesMustHaveSingleOutEdge() {
        assertEquals("非条件分支节点只能有一条出边（多出口无法确定流转路径）: a", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START), defaultApproval("a"),
                                node("e", WorkflowNodeType.END), node("e2", WorkflowNodeType.END)),
                        List.of(edge("s", "a"), edge("a", "e"), edge("a", "e2")))));
    }

    @Test
    void rejectApprovalMayFanOutForRejectGateway() {
        // 带驳回策略的审批节点：构建器自动插入驳回网关驱动多出口，校验豁免单出边约束
        assertDoesNotThrow(() -> WorkflowDesignValidator.validate("k", "名",
                List.of(node("s", WorkflowNodeType.START),
                        approval("a", null, "USER", "1", null, "PREVIOUS"),
                        node("e", WorkflowNodeType.END), node("e2", WorkflowNodeType.END)),
                List.of(edge("s", "a"), edge("a", "e"), edge("a", "e2"))));
    }

    @Test
    void gatewayEdgesNeedConditionOrSingleDefault() {
        List<WorkflowNodeView> nodes = List.of(node("s", WorkflowNodeType.START),
                node("g", WorkflowNodeType.GATEWAY),
                node("e", WorkflowNodeType.END), node("e2", WorkflowNodeType.END));
        assertEquals("条件分支节点 g 的每条出边需配置条件表达式，或指定一条默认边", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名", nodes,
                        List.of(edge("s", "g"), conditionalEdge("g", "e", "${amount > 100}"),
                                edge("g", "e2")))));
        assertEquals("条件分支节点 g 至多只能有一条默认边", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名", nodes,
                        List.of(edge("s", "g"), defaultEdge("g", "e"), defaultEdge("g", "e2")))));
        // 条件 + 单条默认边：合法
        assertDoesNotThrow(() -> WorkflowDesignValidator.validate("k", "名", nodes,
                List.of(edge("s", "g"), conditionalEdge("g", "e", "${amount > 100}"),
                        defaultEdge("g", "e2"))));
    }

    @Test
    void startNeedsExactlyOneOutEdgeAndNoDeadEnds() {
        assertEquals("发起节点必须有且仅有一条出边", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START), node("a", WorkflowNodeType.SERVICE),
                                node("e", WorkflowNodeType.END)),
                        List.of(edge("a", "e")))));
        assertEquals("节点缺少出边（死路）: a", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START), node("a", WorkflowNodeType.SERVICE),
                                node("e", WorkflowNodeType.END)),
                        List.of(edge("s", "a")))));
    }

    @Test
    void everyPathMustReachAnEnd() {
        // 自环死循环：END 存在但从 START 不可达
        assertEquals("从发起节点无法到达任何结束节点", errorOf(() ->
                WorkflowDesignValidator.validate("k", "名",
                        List.of(node("s", WorkflowNodeType.START), defaultApproval("a"),
                                node("e", WorkflowNodeType.END)),
                        List.of(edge("s", "a"), edge("a", "a")))));
    }

    private static String errorOf(Runnable action) {
        try {
            action.run();
            throw new AssertionError("期望抛出 BusinessException 但未抛出");
        } catch (BusinessException e) {
            return e.getMessage();
        }
    }
}
