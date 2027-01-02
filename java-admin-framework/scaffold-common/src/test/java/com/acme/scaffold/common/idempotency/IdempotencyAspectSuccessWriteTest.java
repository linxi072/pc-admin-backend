package com.acme.scaffold.common.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 幂等成功回写瞬时失败的有限重试与过期兜底回归（离线纯单测）。 */
class IdempotencyAspectSuccessWriteTest {

    @Test
    void retriesTransientFailureAndSucceedsWithoutExpiringRecord() {
        FakeIdempotencyService service = new FakeIdempotencyService(2);
        IdempotencyAspect aspect = new IdempotencyAspect(service, new ObjectMapper(), null);

        aspect.completeSuccess("key-1", "scope-1", "ok");

        assertEquals(3, service.markSuccessCalls, "瞬时失败应重试至成功");
        assertEquals(0, service.expireCalls, "成功写入后不应过期记录");
    }

    @Test
    void expiresStuckProcessingAfterAllRetriesFail() {
        FakeIdempotencyService service = new FakeIdempotencyService(10);
        IdempotencyAspect aspect = new IdempotencyAspect(service, new ObjectMapper(), null);

        aspect.completeSuccess("key-2", "scope-2", null);

        assertEquals(IdempotencyAspect.SUCCESS_WRITE_ATTEMPTS, service.markSuccessCalls);
        assertEquals(1, service.expireCalls, "连续失败时须解除 24h PROCESSING 锁定");
    }

    private static final class FakeIdempotencyService extends IdempotencyService {

        private final int failTimes;
        private int markSuccessCalls;
        private int expireCalls;

        FakeIdempotencyService(int failTimes) {
            super(null, new ObjectMapper(), new NoopTransactionManager());
            this.failTimes = failTimes;
        }

        @Override
        public void markSuccess(String key, String scope, Object response) {
            markSuccessCalls++;
            if (markSuccessCalls <= failTimes) {
                throw new IllegalStateException("瞬时数据库抖动");
            }
        }

        @Override
        public void expireProcessing(String key, String scope) {
            expireCalls++;
        }
    }

    private static final class NoopTransactionManager implements PlatformTransactionManager {

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return null;
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    }
}
