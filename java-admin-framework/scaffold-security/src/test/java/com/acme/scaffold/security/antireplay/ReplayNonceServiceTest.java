package com.acme.scaffold.security.antireplay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** nonce 重放判定与 TTL 内突发容量硬上限回归。 */
class ReplayNonceServiceTest {

    private ReplayNonceService service(int ttlSeconds, int maxSize) {
        AntiReplayProperties props = new AntiReplayProperties();
        props.setNonceTtlSeconds(ttlSeconds);
        props.setMaxNonceCacheSize(maxSize);
        return new ReplayNonceService(props);
    }

    @Test
    void nonceIsSingleUseWithinTtlAndReusableAfterExpiry() {
        ReplayNonceService service = service(60, 10);
        assertFalse(service.isReplay("n1", 1_000L));
        assertTrue(service.isReplay("n1", 2_000L));
        assertFalse(service.isReplay("n1", 62_000L));
    }

    @Test
    void ttlBurstCannotExceedMaxSize() {
        ReplayNonceService service = service(60, 8);
        for (int i = 0; i < 40; i++) {
            assertFalse(service.isReplay("n-" + i, 1_000L + i), "首次提交不应误判为重放");
        }
        assertTrue(service.size() <= 8, "TTL 内突发也不得突破 nonce 缓存上限");
        assertTrue(service.isReplay("n-39", 1_040L), "最新 nonce 不应被淘汰，TTL 内仍应拦截重放");
        assertFalse(service.isReplay("n-0", 1_040L), "最早 nonce 应优先被淘汰");
    }

    @Test
    void expiredEntriesAreReclaimedBeforeEviction() {
        ReplayNonceService service = service(10, 4);
        for (int i = 0; i < 4; i++) {
            assertFalse(service.isReplay("old-" + i, 1_000L));
        }
        assertFalse(service.isReplay("new-1", 20_000L));
        assertEquals(1, service.size(), "已过期条目应被清理，无需淘汰未过期条目");
    }
}
