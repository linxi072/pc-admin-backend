package com.acme.scaffold.workflow.monitor.application;

import com.acme.scaffold.workflow.engine.domain.repository.WorkflowEnginePort;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowMonitorServiceTest {

    @Test
    void overdueTasksBeyondTotalShouldReturnEmptyWithoutEngineQuery() {
        WorkflowEnginePort engine = (WorkflowEnginePort) Proxy.newProxyInstance(
                WorkflowEnginePort.class.getClassLoader(),
                new Class<?>[]{WorkflowEnginePort.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "countOverdueTasks" -> 5L;
                    case "overdueTasks" -> throw new AssertionError("越界分页不得调用引擎查询");
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        WorkflowMonitorService service = new WorkflowMonitorService(engine, null, null, null, null);

        var result = service.overdueTasks(3, 10);
        assertEquals(3L, result.page());
        assertEquals(10L, result.size());
        assertEquals(5L, result.total());
        assertTrue(result.records().isEmpty());
    }
}
