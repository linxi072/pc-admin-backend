package com.acme.scaffold.security.ratelimit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * 内存限流器内存有界性回归：桶按「key → (窗口起点, 窗口长度, 计数)」记账，
 * 超过 MAX_BUCKETS 惰性清理仅移除窗口已完全流逝的桶（等价 rollover，不影响正确性），
 * 有效期内桶绝不挤出——历史 IP 不再流失后永久滞留的无界增长被根除。
 */
class InMemoryRateLimiterBoundedTest {

    private static final long NOW = 1_700_000_000_000L;

    @Test
    void purgeShouldRemoveOnlyExpiredBuckets() {
        InMemoryRateLimiter limiter = new InMemoryRateLimiter();
        limiter.tryAcquire("k1", 5, 60, NOW);
        limiter.tryAcquire("k2", 5, 60, NOW);
        assertEquals(2, limiter.size());

        assertEquals(0, limiter.purgeExpired(NOW), "有效期内（窗口未完全流逝）的桶绝不淘汰");
        assertEquals(2, limiter.size());

        assertEquals(2, limiter.purgeExpired(NOW + 60_000L),
                "窗口已完全流逝的桶可安全移除（下次请求本就会自然重置）");
        assertEquals(0, limiter.size());
    }

    @Test
    void overflowShouldTriggerLazyPurgeWithoutEvictingActiveBuckets() {
        InMemoryRateLimiter limiter = new InMemoryRateLimiter();
        // 洪灌超上限个「长窗口」桶：全部处于有效期内，惰性清理一个都不挤出
        for (int i = 0; i < InMemoryRateLimiter.MAX_BUCKETS + 1; i++) {
            limiter.tryAcquire("ip-" + i, 10, 3600, NOW);
        }
        assertEquals(InMemoryRateLimiter.MAX_BUCKETS + 1, limiter.size(),
                "有效期内桶不被挤出，内存有界由窗口 TTL 兜底（单窗口内活跃 key 上限）");
        assertEquals(1, limiter.currentCount("ip-0"), "最早创建的有效桶仍留存且计数正确");
    }

    @Test
    void overflowShouldPurgeExpiredBucketsOnNextAcquire() {
        InMemoryRateLimiter limiter = new InMemoryRateLimiter();
        // 以 1s 短窗口洪灌满仓（全部桶在 NOW 时有效）
        for (int i = 0; i < InMemoryRateLimiter.MAX_BUCKETS; i++) {
            limiter.tryAcquire("burst-" + i, 10, 1, NOW);
        }
        assertEquals(InMemoryRateLimiter.MAX_BUCKETS, limiter.size());
        // 窗口流逝后新 key 触发惰性清理：过期桶全部移除，仅剩新桶
        assertTrue(limiter.tryAcquire("late", 10, 1, NOW + 2_000L));
        assertEquals(1, limiter.size(), "超上限触发惰性清理，过期桶全部移除");
        assertEquals(1, limiter.currentCount("late"));
    }

    @Test
    void windowRolloverAndMultiWindowRulesShouldBeUnaffected() {
        InMemoryRateLimiter limiter = new InMemoryRateLimiter();
        long nextWindow = NOW - (NOW % 10_000L) + 10_000L;
        assertTrue(limiter.tryAcquire("k", 1, 10, NOW));
        assertTrue(limiter.tryAcquire("k", 1, 3600, NOW), "同一 key 不同窗口规则各自计数（互不挤占）");
        assertFalse(limiter.tryAcquire("k", 1, 3600, NOW), "3600s 窗口第二次拒绝");
        assertTrue(limiter.tryAcquire("k", 1, 10, nextWindow), "10s 窗口 rollover 后重置");
    }
}
