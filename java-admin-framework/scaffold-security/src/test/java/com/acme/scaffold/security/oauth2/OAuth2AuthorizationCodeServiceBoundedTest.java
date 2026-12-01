package com.acme.scaffold.security.oauth2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.security.jwt.JwtProperties;
import com.acme.scaffold.security.oauth2.OAuth2AuthorizationCodeService.CodeContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * OAuth2 授权码消费留痕内存有界性回归：留痕按 jti→过期时间记账、超上限惰性清理只淘汰
 * 已过期条目（绝不挤出有效留痕）、条带锁替换 per-jti 锁后一次性语义与并发双花防护不变。
 */
class OAuth2AuthorizationCodeServiceBoundedTest {

    private static final String CLIENT_ID = "client-1";
    private static final String REDIRECT = "https://admin.example.com/cb";

    private static CodeContext context() {
        return new CodeContext(42L, "alice", 1, Set.of("read"), Set.of("USER"),
                CLIENT_ID, "read", REDIRECT, "", "", 7L);
    }

    private static OAuth2AuthorizationCodeService service(int maxTrackedJtis) {
        return new OAuth2AuthorizationCodeService(new RsaKeyProvider(new JwtProperties()), maxTrackedJtis);
    }

    @Test
    void purgeShouldRemoveOnlyExpiredTraces() {
        OAuth2AuthorizationCodeService service = service(100);
        for (int i = 0; i < 3; i++) {
            service.consume(service.issue(CLIENT_ID, REDIRECT, context()), CLIENT_ID, REDIRECT, null);
        }
        assertEquals(3, service.trackedJtiCount(), "消费留痕按 jti 记账");

        long now = System.currentTimeMillis();
        assertEquals(0, service.purgeExpiredJtis(now),
                "有效期内（60s TTL）的留痕绝不淘汰");
        assertEquals(3, service.purgeExpiredJtis(now + 61_000),
                "过期条目（过期码在解码阶段即被拒绝，不可能再次兑换）可安全清理");
        assertEquals(0, service.trackedJtiCount());
    }

    @Test
    void overflowShouldTriggerLazyPurgeWithoutEvictingValidTraces() {
        OAuth2AuthorizationCodeService service = service(2);
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            String code = service.issue(CLIENT_ID, REDIRECT, context());
            service.consume(code, CLIENT_ID, REDIRECT, null);
            codes.add(code);
        }
        assertEquals(3, service.trackedJtiCount(),
                "超上限触发惰性清理，但全部留痕仍在有效期内——一个都不挤出（内存有界由 TTL 兜底：消费速率×60s）");
        assertThrows(BusinessException.class,
                () -> service.consume(codes.get(0), CLIENT_ID, REDIRECT, null),
                "留痕不被挤出，一次性语义不受容量压力影响");
    }

    @Test
    void singleUseSemanticsShouldHoldUnderStripedLock() {
        OAuth2AuthorizationCodeService service = service(100);
        String code = service.issue(CLIENT_ID, REDIRECT, context());

        service.consume(code, CLIENT_ID, REDIRECT, null);
        assertThrows(BusinessException.class,
                () -> service.consume(code, CLIENT_ID, REDIRECT, null),
                "条带锁替换 per-jti 锁后，重放仍被留痕挡下");
    }

    @Test
    void concurrentConsumeShouldStaySingleUse() throws Exception {
        OAuth2AuthorizationCodeService service = service(100);
        String code = service.issue(CLIENT_ID, REDIRECT, context());
        int threads = 8;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            tasks.add(() -> {
                barrier.await();
                try {
                    service.consume(code, CLIENT_ID, REDIRECT, null);
                    return true;
                } catch (BusinessException e) {
                    return false;
                }
            });
        }
        try {
            List<Future<Boolean>> results = pool.invokeAll(tasks);
            int successes = 0;
            for (Future<Boolean> result : results) {
                if (result.get(5, TimeUnit.SECONDS)) {
                    successes++;
                }
            }
            assertEquals(1, successes, "同一授权码并发兑换只能成功一次（条带锁临界区语义不变）");
        } finally {
            pool.shutdownNow();
        }
    }
}
