package com.acme.scaffold.common.event;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 事务提交后发布领域事件的工具回归。 */
class EventPublishersTest {

    private static final DomainEvent EVENT = new DomainEvent(null, "test") {
    };

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void publishesImmediatelyWithoutTransaction() {
        AtomicInteger published = new AtomicInteger();
        EventPublisher publisher = countingPublisher(published);
        EventPublishers.publishAfterCommit(publisher, EVENT);
        assertEquals(1, published.get());
    }

    @Test
    void defersUntilCommitAndSkipsRollback() {
        AtomicInteger published = new AtomicInteger();
        EventPublisher publisher = countingPublisher(published);
        TransactionSynchronizationManager.initSynchronization();
        EventPublishers.publishAfterCommit(publisher, EVENT);
        assertEquals(0, published.get(), "事务未提交前不得广播");

        TransactionSynchronization sync = TransactionSynchronizationManager.getSynchronizations().iterator().next();
        sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertEquals(0, published.get(), "回滚不得广播");

        // 新事务中提交则应广播一次
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.initSynchronization();
        EventPublishers.publishAfterCommit(publisher, EVENT);
        for (TransactionSynchronization s : TransactionSynchronizationManager.getSynchronizations()) {
            s.afterCommit();
        }
        assertEquals(1, published.get());
    }

    @Test
    void runAfterCommitDefersCacheInvalidationUntilCommit() {
        AtomicInteger runs = new AtomicInteger();
        TransactionSynchronizationManager.initSynchronization();
        EventPublishers.runAfterCommit(runs::incrementAndGet);
        assertEquals(0, runs.get(), "事务提交前不得失效缓存");

        TransactionSynchronizationManager.getSynchronizations().iterator().next()
                .afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertEquals(0, runs.get(), "事务回滚不得失效缓存");

        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.initSynchronization();
        EventPublishers.runAfterCommit(runs::incrementAndGet);
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertEquals(1, runs.get());
    }

    private static EventPublisher countingPublisher(AtomicInteger counter) {
        return new EventPublisher() {
            @Override
            public void publish(DomainEvent event) {
                counter.incrementAndGet();
            }

            @Override
            public void publishAll(List<? extends DomainEvent> events) {
                counter.addAndGet(events.size());
            }
        };
    }
}
