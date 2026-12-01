package com.acme.scaffold.kafka.consumer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.kafka.consumer.domain.model.KafkaOrderedConsumerProperties;
import com.acme.scaffold.kafka.consumer.domain.model.OrderedRecord;
import com.acme.scaffold.kafka.consumer.domain.model.PoisonMessage;
import com.acme.scaffold.kafka.consumer.domain.repository.RecordSource;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * 有序消费容器内存有界性回归：死信存储容量上限、位点失败计数表惰性清理，
 * 以及正常路径（成功后清计数）不受影响。单条分发直接驱动（无 broker、无退避延迟）。
 */
class OrderedKafkaConsumerBoundTest {

    private static final OrderedRecordHandler ALWAYS_FAIL =
            record -> { throw new IllegalStateException("boom"); };

    private static OrderedKafkaConsumer consumer(OrderedRecordHandler handler) {
        RecordSource source = new RecordSource() {
            @Override
            public List<OrderedRecord> poll(Duration timeout) {
                return List.of();
            }

            @Override
            public void commitSync() {
            }
        };
        return new OrderedKafkaConsumer(source, handler,
                new KafkaOrderedConsumerProperties(true, "b:9092", "g", "t", null, 0));
    }

    /** 无 key/无版本的记录：跳过版本表，位点 = topic-partition-offset 由 offset 区分。 */
    private static OrderedRecord record(long offset) {
        return new OrderedRecord("t", 0, offset, null, 0L, null, "{}");
    }

    private static void failDispatch(OrderedKafkaConsumer consumer, OrderedRecord record) {
        try {
            consumer.dispatch(record);
            throw new AssertionError("handler 必然失败，dispatch 应上抛");
        } catch (RuntimeException expected) {
            // 既有语义：失败上抛 → 本批放弃提交
        }
    }

    @Test
    void poisonStoreShouldCapAtMaxEntries() {
        OrderedKafkaConsumer consumer = consumer(ALWAYS_FAIL);
        long offset = 0;
        for (int i = 0; i < OrderedKafkaConsumer.MAX_POISON_ENTRIES + 1; i++) {
            for (int attempt = 0; attempt < 3; attempt++) {
                failDispatch(consumer, record(offset));
            }
            offset++;
        }
        assertEquals(OrderedKafkaConsumer.MAX_POISON_ENTRIES, consumer.poisonStoreSize(),
                "死信存储必须封顶（超出部分仅计数不入存）");
        assertEquals(OrderedKafkaConsumer.MAX_POISON_ENTRIES + 1, consumer.poisonCount(),
                "毒消息判定计数不受入存上限影响");
        assertEquals(OrderedKafkaConsumer.MAX_POISON_ENTRIES, consumer.poisonEntries().size(),
                "快照返回副本且与存储一致");
    }

    @Test
    void poisonUnderCapShouldSupportRetryAndDiscard() {
        OrderedKafkaConsumer consumer = consumer(ALWAYS_FAIL);
        for (int i = 0; i < 3; i++) {
            failDispatch(consumer, record(42));
        }
        assertEquals(1, consumer.poisonStoreSize());
        PoisonMessage poison = consumer.poisonEntries().get(0);
        assertEquals(42L, poison.offset());
        assertEquals(3, poison.attempts());

        // 补偿：清除位点失败计数，使上游重投后可被重新处理
        assertTrue(consumer.retryPoison(poison.id()));
        assertEquals(0, consumer.poisonStoreSize());
        assertEquals(0, consumer.trackedSiteCount(), "补偿须一并清除该位点失败计数");

        // 丢弃：仅移除死信留痕
        for (int i = 0; i < 3; i++) {
            failDispatch(consumer, record(43));
        }
        PoisonMessage second = consumer.poisonEntries().get(0);
        assertTrue(consumer.discardPoison(second.id()));
        assertEquals(0, consumer.poisonStoreSize());
        assertEquals(1, consumer.trackedSiteCount(),
                "丢弃不移除位点计数（毒消息仍按位点跳过）；位点 42 的计数已在补偿时清除");
    }

    @Test
    void attemptsTableShouldTrimStaleSitesButKeepPoisonedOnes() {
        OrderedKafkaConsumer consumer = consumer(ALWAYS_FAIL);
        // 位点 0 顶到毒阈值：入死信存储且计数保留
        for (int i = 0; i < 3; i++) {
            failDispatch(consumer, record(0));
        }
        // 洪灌 MAX_TRACKED_SITES 个「失败一次」的中继位点，触发惰性清理
        long offset = 1;
        for (int i = 0; i < OrderedKafkaConsumer.MAX_TRACKED_SITES; i++) {
            failDispatch(consumer, record(offset++));
        }
        assertEquals(1, consumer.trackedSiteCount(),
                "未达毒阈值的陈旧计数全部被清理，仅保留已毒位点（防重复处理）");
        assertEquals(1, consumer.poisonStoreSize(), "已毒位点不因清理而重置");
    }

    @Test
    void successShouldClearSiteCounterAndNotAffectHandledCount() {
        Set<Long> failedOnce = ConcurrentHashMap.newKeySet();
        AtomicInteger handled = new AtomicInteger();
        OrderedKafkaConsumer consumer = consumer(record -> {
            if (failedOnce.add(record.offset())) {
                throw new IllegalStateException("first attempt fails");
            }
            handled.incrementAndGet();
        });
        OrderedKafkaConsumer c = consumer;
        failDispatch(c, record(7));
        assertEquals(1, c.trackedSiteCount());
        c.dispatch(record(7));
        assertEquals(0, c.trackedSiteCount(), "处理成功须清空该位点历史失败计数");
        assertEquals(1, c.handledCount());
        assertEquals(0, c.poisonCount());
    }
}
