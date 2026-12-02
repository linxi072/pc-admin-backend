package com.acme.scaffold.monitor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.monitor.detection.NPlusOneProbe;
import com.acme.scaffold.monitor.detection.NPlusOneSuspectRegistry;
import com.acme.scaffold.monitor.domain.NPlusOneStatusView;
import com.acme.scaffold.monitor.domain.NPlusOneSuspectView;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * N+1 运维查询服务回归：limit 校验（1~200 之外 400）、留存事件倒序映射为视图、
 * 状态视图装配（阈值/容量/当前条数/累计越限/最近登记时间）、清空仅清列表而
 * 累计口径保持单调。探测与留存组件用真实实例（纯 Java、无外部依赖）。
 */
class NPlusOneServiceTest {

    private NPlusOneProbe probe;
    private NPlusOneSuspectRegistry registry;
    private NPlusOneService service;

    @BeforeEach
    void setUp() {
        probe = new NPlusOneProbe();
        registry = new NPlusOneSuspectRegistry(10);
        service = new NPlusOneService(probe, registry);
    }

    @Test
    void recentSuspectsShouldValidateLimitBounds() {
        assertEquals("查询条数需在 1~" + NPlusOneService.MAX_LIMIT + " 之间",
                assertThrows(BusinessException.class, () -> service.recentSuspects(0)).getMessage());
        assertEquals("查询条数需在 1~" + NPlusOneService.MAX_LIMIT + " 之间",
                assertThrows(BusinessException.class, () -> service.recentSuspects(NPlusOneService.MAX_LIMIT + 1))
                        .getMessage());
    }

    @Test
    void recentSuspectsShouldReturnLatestFirstMappedViews() {
        registry.record("fp-a", "sql a", 2);
        registry.record("fp-b", "sql b", 3);

        List<NPlusOneSuspectView> views = service.recentSuspects(10);

        assertEquals(2, views.size());
        assertEquals("fp-b", views.get(0).fingerprint());
        assertEquals("fp-a", views.get(1).fingerprint());
        assertEquals("sql a", views.get(1).sampleSql());
        assertEquals(2, views.get(1).count());
        assertEquals(Thread.currentThread().getName(), views.get(0).threadName());
        assertTrue(views.get(0).timestampMillis() > 0);
    }

    @Test
    void statusShouldAssembleProbeAndRegistryState() {
        assertEquals(new NPlusOneStatusView(10, 10, 0, 0, 0), service.status());

        registry.record("fp", "sql", 2);
        NPlusOneStatusView after = service.status();
        assertEquals(10, after.threshold());
        assertEquals(10, after.capacity());
        assertEquals(1, after.registrySize());
        assertEquals(1, after.totalBreaches());
        assertTrue(after.lastBreachAtEpochMillis() > 0);
    }

    @Test
    void clearShouldEmptyBufferButKeepCumulativeTotals() {
        registry.record("fp", "sql", 2);
        long totalBefore = service.status().totalBreaches();

        assertTrue(service.clear());

        assertEquals(List.of(), service.recentSuspects(10));
        // 累计越限次数与最近登记时间不清零（评估告警频率的单调口径）
        assertEquals(totalBefore, service.status().totalBreaches());
        assertTrue(service.status().lastBreachAtEpochMillis() > 0);
    }
}
