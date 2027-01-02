package com.acme.scaffold.security.token.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 改密 / 忘记密码直写版本号时的缓存失效契约回归（不依赖数据库与 Spring 容器）。 */
class TokenVersionServiceInvalidationTest {

    @Test
    void invalidateUserEvictsCachedVersionAndAdvancesGeneration() {
        TokenVersionCache cache = new TokenVersionCache(30_000L);
        TokenVersionService service = new TokenVersionService(null, null, cache);
        long generation = cache.generation();

        cache.put(7L, 3);
        assertEquals(3, cache.get(7L));

        service.invalidateUser(7L);
        assertNull(cache.get(7L), "改密后旧版本缓存项必须立即失效");
        assertFalse(cache.putIfGeneration(7L, 3, generation), "失效前的旧读回填必须被代次屏障拒绝");

        long nextGeneration = cache.generation();
        cache.put(7L, 4);
        assertEquals(4, cache.get(7L));

        service.invalidateUser(null);
        assertEquals(4, cache.get(7L), "null 用户 ID 不应影响其他缓存项");
        assertEquals(nextGeneration, cache.generation());
    }
}
