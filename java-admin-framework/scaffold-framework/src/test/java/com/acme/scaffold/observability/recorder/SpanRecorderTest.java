package com.acme.scaffold.observability.recorder;

import com.acme.scaffold.observability.export.OtlpSpan;
import com.acme.scaffold.observability.export.ObservabilityProperties;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** SpanRecorder 并发 record / clear 计数与缓冲一致性回归。 */
class SpanRecorderTest {

    @Test
    void clearAndConcurrentRecordStayConsistent() throws Exception {
        ObservabilityProperties props = new ObservabilityProperties();
        props.getRecorder().setEnabled(true);
        props.getRecorder().setCapacity(32);
        SpanRecorder recorder = new SpanRecorder(props);

        int threads = 4;
        int perThread = 250;
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> workers = java.util.stream.IntStream.range(0, threads)
                .mapToObj(t -> new Thread(() -> {
                    await(start);
                    for (int i = 0; i < perThread; i++) {
                        OtlpSpan.StatusCode status = i % 2 == 0
                                ? OtlpSpan.StatusCode.OK : OtlpSpan.StatusCode.ERROR;
                        recorder.record(new OtlpSpan("trace", "span", null, "GET /api",
                                OtlpSpan.Kind.SERVER, 1L, 2L, List.of(), status, null, 1L));
                    }
                }))
                .toList();
        AtomicBoolean inconsistent = new AtomicBoolean();
        Thread clearer = new Thread(() -> {
            await(start);
            for (int i = 0; i < 100; i++) {
                recorder.clear();
                SpanRecorder.RecorderStats s = recorder.stats();
                if (s.size() == 0 && s.okCount() + s.errorCount() + s.unsetCount() != 0) {
                    inconsistent.set(true);
                }
            }
        });
        workers.forEach(Thread::start);
        clearer.start();
        start.countDown();
        for (Thread worker : workers) {
            worker.join();
        }
        clearer.join();

        assertFalse(inconsistent.get(), "clear 返回后不得出现缓冲为空但计数非零");
        recorder.clear();
        SpanRecorder.RecorderStats stats = recorder.stats();
        assertEquals(0, stats.size());
        assertEquals(0L, stats.okCount() + stats.errorCount() + stats.unsetCount());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
