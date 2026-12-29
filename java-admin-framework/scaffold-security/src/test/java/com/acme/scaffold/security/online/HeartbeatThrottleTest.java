package com.acme.scaffold.security.online;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 心跳节流的间隔语义与并发独占配额回归。 */
class HeartbeatThrottleTest {

    @Test
    void intervalIsEnforced() {
        HeartbeatThrottle throttle = new HeartbeatThrottle(5_000L);
        assertTrue(throttle.tryAcquire("1|dev", 10_000L));
        assertFalse(throttle.tryAcquire("1|dev", 14_999L));
        assertTrue(throttle.tryAcquire("1|dev", 15_000L));
        assertTrue(throttle.tryAcquire("2|dev", 15_000L));
    }

    @Test
    void concurrentCallsGrantOnlyOneQuotaPerInterval() throws Exception {
        HeartbeatThrottle throttle = new HeartbeatThrottle(10_000L);
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return throttle.tryAcquire("same-key", 20_000L);
                }));
            }
            start.countDown();
            int granted = 0;
            for (Future<Boolean> f : results) {
                if (f.get()) granted++;
            }
            assertEquals(1, granted, "同间隔内并发请求只应放行一次心跳写库");
            assertEquals(1, throttle.size());
        } finally {
            pool.shutdownNow();
        }
    }
}
