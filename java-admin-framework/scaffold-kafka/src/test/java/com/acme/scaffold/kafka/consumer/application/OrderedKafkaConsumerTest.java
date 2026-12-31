package com.acme.scaffold.kafka.consumer.application;

import com.acme.scaffold.kafka.consumer.domain.model.KafkaOrderedConsumerProperties;
import com.acme.scaffold.kafka.consumer.domain.model.OrderedRecord;
import com.acme.scaffold.kafka.consumer.domain.repository.RecordSource;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 有序消费三张内存表有界 LRU 淘汰回归。 */
class OrderedKafkaConsumerTest {

    @Test
    void inMemoryTablesAreBounded() {
        AtomicBoolean fail = new AtomicBoolean(false);
        OrderedRecordHandler handler = record -> {
            if (fail.get()) {
                throw new IllegalStateException("boom");
            }
        };
        OrderedKafkaConsumer consumer = new OrderedKafkaConsumer(
                new RecordSource() {
                    @Override public List<OrderedRecord> poll(Duration timeout) { return List.of(); }
                    @Override public void commitSync() { }
                },
                handler,
                new KafkaOrderedConsumerProperties(false, "", "", "t", Duration.ofMillis(10), 10),
                2, 3, 2);

        consumer.dispatch(record(1L, "k1", 1L));
        consumer.dispatch(record(2L, "k2", 1L));
        consumer.dispatch(record(3L, "k3", 1L));
        assertEquals(2, consumer.processedVersionTableSize(), "版本表必须受上限约束");
        consumer.dispatch(record(4L, "k1", 1L));
        assertEquals(4L, consumer.handledCount(), "被 LRU 淘汰的 key 再次出现应按首次处理");

        fail.set(true);
        for (long offset = 10L; offset <= 12L; offset++) {
            for (int i = 0; i < 3; i++) {
                try {
                    consumer.dispatch(record(offset, "p" + offset, 1L));
                } catch (IllegalStateException ignored) {
                    // 毒消息判定预期抛出异常以放弃本批提交
                }
            }
        }
        assertEquals(3L, consumer.poisonCount());
        assertEquals(2, consumer.poisonStoreSize(), "死信表必须受上限约束");
        assertEquals(2, consumer.poisonEntries().size());
        String survivingId = consumer.poisonEntries().get(0).id();
        assertTrue(consumer.retryPoison(survivingId));
        assertFalse(consumer.retryPoison("missing-id"));

        // 已被死信 LRU 淘汰的位点（offset=10）不得仅凭失败计数静默跳过并随批提交位移
        for (int i = 0; i < 3; i++) {
            try {
                consumer.dispatch(record(10L, "p10", 1L));
            } catch (IllegalStateException ignored) {
                // 预期重新计数并重新生成死信留痕
            }
        }
        assertEquals(4L, consumer.poisonCount(), "死信淘汰后重投应重新判定并留痕，而非静默跳过");
    }

    private static OrderedRecord record(long offset, String key, Long version) {
        return new OrderedRecord("t", 0, offset, key, 0L, version, "{}");
    }
}
