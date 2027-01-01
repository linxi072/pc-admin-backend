package com.acme.scaffold.security.ratelimit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 内存限流器窗口重置与桶数量上限回归。 */
class InMemoryRateLimiterTest {

    @Test
    void windowResetsAndCountReflectsCurrentWindow() {
        InMemoryRateLimiter limiter = new InMemoryRateLimiter();
        assertTrue(limiter.tryAcquire("ip", 2, 10, 1_000L));
        assertTrue(limiter.tryAcquire("ip", 2, 10, 2_000L));
        assertFalse(limiter.tryAcquire("ip", 2, 10, 3_000L));
        assertEquals(2, limiter.currentCount("ip"));
        assertTrue(limiter.tryAcquire("ip", 2, 10, 11_000L));
        assertEquals(1, limiter.currentCount("ip"));
    }

    @Test
    void bucketsAreBoundedUnderRandomKeyFlood() {
        InMemoryRateLimiter limiter = new InMemoryRateLimiter();
        for (int i = 0; i < InMemoryRateLimiter.MAX_BUCKETS + 500; i++) {
            limiter.tryAcquire("ip-" + i, 10, 60, 1_000L);
        }
        assertTrue(limiter.bucketCount() <= InMemoryRateLimiter.MAX_BUCKETS,
                "限流桶数不得超过内存上限");
        // 大量随机 key 清理不应破坏正常 key 的限流语义
        assertTrue(limiter.tryAcquire("hot", 2, 60, 1_000L));
        assertTrue(limiter.tryAcquire("hot", 2, 60, 1_000L));
        assertFalse(limiter.tryAcquire("hot", 2, 60, 1_000L));
    }

    @Test
    void invalidWindowOrThresholdDeniesWithoutException() {
        InMemoryRateLimiter limiter = new InMemoryRateLimiter();
        assertFalse(limiter.tryAcquire("ip", 10, 0, 1_000L));
        assertFalse(limiter.tryAcquire("ip", 10, -5, 1_000L));
        assertFalse(limiter.tryAcquire("ip", 0, 60, 1_000L));
        assertFalse(limiter.tryAcquire(null, 10, 60, 1_000L));
        assertEquals(0, limiter.bucketCount());
    }
}
