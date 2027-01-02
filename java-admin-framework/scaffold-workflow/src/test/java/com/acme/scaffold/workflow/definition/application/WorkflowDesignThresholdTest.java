package com.acme.scaffold.workflow.definition.application;

import com.acme.scaffold.workflow.definition.dto.design.WorkflowNodeDTO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorkflowDesignThresholdTest {

    private static WorkflowNodeDTO ratioNode(String ratio) {
        return new WorkflowNodeDTO("n1", null, "审批", "RATIO", new BigDecimal(ratio),
                null, null, null, null, null, null, null, null, null);
    }

    @Test
    void ratioThresholdShouldNotOvershootOnExactDecimalProducts() {
        // 25 * 0.28 与 100 * 0.07 在 double 下分别为 7.000000000000001 / 7.000000000000001，
        // 旧实现 Math.ceil 会错误抬高一格，导致整除比例多要求一人审批
        assertEquals(7, WorkflowDesignService.computeThreshold(ratioNode("0.28"), 25));
        assertEquals(7, WorkflowDesignService.computeThreshold(ratioNode("0.07"), 100));
        assertEquals(28, WorkflowDesignService.computeThreshold(ratioNode("0.56"), 50));
    }

    @Test
    void ratioThresholdShouldClampAndRoundUpNonExactProducts() {
        assertEquals(3, WorkflowDesignService.computeThreshold(ratioNode("0.3"), 8));
        assertEquals(10, WorkflowDesignService.computeThreshold(ratioNode("1.00"), 10));
        assertEquals(10, WorkflowDesignService.computeThreshold(ratioNode("1.50"), 10));
        assertEquals(1, WorkflowDesignService.computeThreshold(ratioNode("0.01"), 1));
    }
}
