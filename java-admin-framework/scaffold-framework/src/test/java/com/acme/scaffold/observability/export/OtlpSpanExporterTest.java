package com.acme.scaffold.observability.export;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** OTLP 异步导出队列的非阻塞与有界丢弃回归。 */
class OtlpSpanExporterTest {

    private static List<OtlpSpan> batch(int i) {
        OtlpSpan span = new OtlpSpan(
                String.format("%032x", i), String.format("%016x", i), null,
                "GET /api/test", OtlpSpan.Kind.SERVER, 1_000L, 2_000L,
                List.of(), OtlpSpan.StatusCode.OK, null, null);
        return List.of(span);
    }

    @Test
    void exportDoesNotBlockRequestThreadAndDropsWhenQueueFull() {
        // 不可达端点 + 短超时模拟 Collector 故障
        OtlpSpanExporter exporter = new OtlpSpanExporter(
                true, "http://127.0.0.1:1/v1/traces", "test", 100);
        try {
            long t0 = System.nanoTime();
            for (int i = 0; i < OtlpSpanExporter.MAX_PENDING_BATCHES + 50; i++) {
                exporter.export(batch(i));
            }
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue(elapsedMs < 2_000, "Collector 故障时 export 不得同步阻塞 HTTP 请求线程");
            assertTrue(exporter.pendingBatches() <= OtlpSpanExporter.MAX_PENDING_BATCHES);
            assertTrue(exporter.droppedBatches() > 0, "队列满后应计数丢弃而非无界排队");
        } finally {
            exporter.shutdown();
        }
    }
}
