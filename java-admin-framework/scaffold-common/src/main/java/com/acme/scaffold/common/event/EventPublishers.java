package com.acme.scaffold.common.event;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 事务安全的领域事件发布辅助：存在活动事务时延后至 {@code afterCommit}，
 * 无事务时直接发布，避免「事务回滚但事件已广播」导致下游消费未落库数据。
 *
 * <p>与 {@code ImMessageService#publishAfterCommit} 同口径，抽为公共工具供各业务模块复用。</p>
 */
public final class EventPublishers {

    private EventPublishers() {
    }

    public static void publishAfterCommit(EventPublisher publisher, DomainEvent event) {
        runAfterCommit(() -> publisher.publish(event));
    }

    /** 事务提交后执行回调（如失效内存缓存）；无活动事务时立即执行。 */
    public static void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
