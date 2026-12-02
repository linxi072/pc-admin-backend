package com.acme.scaffold.monitor.health;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * 就绪探针回归：数据库可用 → UP（message=ok，details.database=up）；不可用 →
 * DOWN（message=database unavailable，details.database=down）。可降级依赖（缓存等）
 * 不参与就绪判定——只看数据库。
 */
class ReadinessServiceTest {

    @Test
    void checkShouldReportUpWhenDatabaseAvailable() {
        ReadinessService service = new ReadinessService(() -> true);

        ProbeResult result = service.check();

        assertEquals(ProbeStatus.UP, result.status());
        assertEquals("ok", result.message());
        assertEquals("up", result.details().get("database"));
    }

    @Test
    void checkShouldReportDownWhenDatabaseUnavailable() {
        ReadinessService service = new ReadinessService(() -> false);

        ProbeResult result = service.check();

        assertEquals(ProbeStatus.DOWN, result.status());
        assertEquals("database unavailable", result.message());
        assertEquals("down", result.details().get("database"));
    }
}
