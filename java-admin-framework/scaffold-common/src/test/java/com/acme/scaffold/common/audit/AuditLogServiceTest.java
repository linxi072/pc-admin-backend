package com.acme.scaffold.common.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 嵌套 REQUIRES_NEW 事务审计留痕回归：内层已提交记录不随外层回滚丢失，
 * 且同一事务内多条记录仍合并为单次批量提交。
 */
class AuditLogServiceTest {

    private final AtomicInteger submittedBatches = new AtomicInteger();
    private final Executor executor = runnable -> {
        submittedBatches.incrementAndGet();
        runnable.run();
    };
    private final AuditLogService service = new AuditLogService(null, executor, new ObjectMapper());

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void nestedInnerCommitSurvivesOuterRollback() {
        TransactionSynchronizationManager.initSynchronization();
        service.saveAsync(AuditRecord.of("m", "t", "outer-before"));
        List<TransactionSynchronization> outerSyncs =
                new ArrayList<>(TransactionSynchronizationManager.getSynchronizations());

        // 模拟 REQUIRES_NEW：挂起外层同步器，开启内层事务
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.initSynchronization();
        service.saveAsync(AuditRecord.of("m", "t", "inner"));
        service.saveAsync(AuditRecord.of("m", "t", "inner-2"));
        TransactionSynchronization inner = TransactionSynchronizationManager.getSynchronizations().iterator().next();
        inner.afterCommit();
        inner.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
        assertEquals(1, submittedBatches.get(), "内层事务 2 条记录应合并为单次批量落库");

        // 恢复外层事务并最终回滚
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.initSynchronization();
        outerSyncs.forEach(TransactionSynchronizationManager::registerSynchronization);
        service.saveAsync(AuditRecord.of("m", "t", "outer-after"));
        for (TransactionSynchronization sync : outerSyncs) {
            sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        }
        assertEquals(1, submittedBatches.get(), "外层回滚不得冲刷其缓冲，且不影响内层已提交记录");
    }
}
