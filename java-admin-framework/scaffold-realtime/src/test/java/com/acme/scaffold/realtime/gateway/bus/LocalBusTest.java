package com.acme.scaffold.realtime.gateway.bus;

import com.acme.scaffold.common.messaging.domain.Envelope;
import com.acme.scaffold.common.messaging.domain.Tier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 本地内存总线：并发追加与环形裁剪有界性回归。 */
class LocalBusTest {

    @Test
    void concurrentProduceShouldNeverExceedRetainedLimit() throws Exception {
        LocalBus bus = new LocalBus();
        int threads = 8;
        int rounds = 400; // 总量远超 MAX_RETAINED，必然反复触发裁剪
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int worker = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < rounds; i++) {
                        bus.produce(envelope(worker + "-" + i), Tier.RT);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
            assertTrue(bus.snapshot().size() <= LocalBus.MAX_RETAINED,
                    "留存快照不得超过上限，实际=" + bus.snapshot().size());
            assertEquals((long) threads * rounds, bus.metrics().produced());
        } finally {
            pool.shutdownNow();
            bus.close();
        }
    }

    private static Envelope envelope(String id) {
        return Envelope.upstream(id, "room-1", new byte[] {1}, 1_700_000_000_000L, "trace-1");
    }
}
