package com.acme.scaffold.security.token.service;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Token 版本缓存失效代次屏障回归。 */
class TokenVersionCacheTest {

    @Test
    void staleReadCannotBackfillAfterInvalidation() {
        TokenVersionCache cache = new TokenVersionCache(30_000L);
        long generation = cache.generation();
        cache.invalidate(List.of(1L));
        assertFalse(cache.putIfGeneration(1L, 3, generation), "失效后的旧代次回填必须被拒绝");
        assertNull(cache.get(1L));

        generation = cache.generation();
        assertTrue(cache.putIfGeneration(1L, 4, generation));
        assertEquals(4, cache.get(1L));

        cache.clear();
        assertFalse(cache.putIfGeneration(1L, 4, generation), "clear 后旧代次回填必须被拒绝");
        assertNull(cache.get(1L));
    }

    @Test
    void concurrentInvalidateAndStaleBackfillMustNotLeaveOldVersion() throws Exception {
        TokenVersionCache cache = new TokenVersionCache(30_000L);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 200; round++) {
                long oldGeneration = cache.generation();
                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<?> invalidator = pool.submit(() -> {
                    try {
                        barrier.await();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    cache.invalidate(List.of(1L));
                });
                Future<?> backfiller = pool.submit(() -> {
                    try {
                        barrier.await();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    cache.putIfGeneration(1L, 3, oldGeneration);
                });
                invalidator.get(5, TimeUnit.SECONDS);
                backfiller.get(5, TimeUnit.SECONDS);
                assertNull(cache.get(1L), "失效与旧代次回填并发后不得残留旧版本（round=" + round + "）");
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
