package com.acme.scaffold.security.token.service;

import java.util.List;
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
}
