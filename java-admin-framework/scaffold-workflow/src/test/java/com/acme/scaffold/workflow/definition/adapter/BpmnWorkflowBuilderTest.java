package com.acme.scaffold.workflow.definition.adapter;

import com.acme.scaffold.workflow.definition.dto.design.WorkflowEdgeDTO;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowNodeDTO;
import com.acme.scaffold.workflow.support.WorkflowNodeType;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SERVICE/CC 节点委托表达式（Spring Bean 解析）回归。 */
class BpmnWorkflowBuilderTest {

    private static WorkflowNodeDTO node(String id, WorkflowNodeType type) {
        return new WorkflowNodeDTO(id, type, id, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static WorkflowEdgeDTO edge(String id, String src, String target) {
        return new WorkflowEdgeDTO(id, src, target, null, null);
    }

    @Test
    void serviceAndCcTasksUseSpringBeanDelegateExpressions() {
        String xml = BpmnWorkflowBuilder.build("testFlow", "测试流程",
                List.of(node("s1", WorkflowNodeType.START),
                        node("svc1", WorkflowNodeType.SERVICE),
                        node("cc1", WorkflowNodeType.CC),
                        node("e1", WorkflowNodeType.END)),
                List.of(edge("e1", "s1", "svc1"),
                        edge("e2", "svc1", "cc1"),
                        edge("e3", "cc1", "e1")));

        assertTrue(xml.contains("${genericStepDelegate}"), "SERVICE 节点应使用 Spring Bean 委托表达式");
        assertTrue(xml.contains("${ccStepDelegate}"), "CC 节点应使用 Spring Bean 委托表达式");
        assertFalse(xml.contains("com.acme.scaffold.workflow.engine.adapter.step."),
                "不得按 FQCN 反射无参构造创建由 Spring 管理的委托");
    }
}
