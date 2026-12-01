package com.acme.scaffold.kafka.consumer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.acme.scaffold.kafka.consumer.domain.model.KafkaOrderedConsumerProperties;
import com.acme.scaffold.kafka.consumer.domain.model.OrderedRecord;
import com.acme.scaffold.kafka.consumer.domain.repository.RecordSource;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 版本去重表内存有界性回归：LRU 容量封顶、逐出后的「首次见到一律处理」回落语义
 * （与重启清零恢复模型一致）、热点 key 访问刷新留存。单条分发直接驱动（无 broker）。
 */
class OrderedKafkaConsumerVersionTableTest {

    private static OrderedKafkaConsumer consumer() {
        RecordSource source = new RecordSource() {
            @Override
            public List<OrderedRecord> poll(Duration timeout) {
                return List.of();
            }

            @Override
            public void commitSync() {
            }
        };
        return new OrderedKafkaConsumer(source, record -> { },
                new KafkaOrderedConsumerProperties(true, "b:9092", "g", "t", null, 0));
    }

    /** 带 key/版本的记录：版本表按 key 占位。 */
    private static OrderedRecord record(String key, long version, long offset) {
        return new OrderedRecord("t", 0, offset, key, 0L, version, "{}");
    }

    @Test
    void versionTableShouldCapAtMaxEntries() {
        OrderedKafkaConsumer consumer = consumer();
        long offset = 0;
        for (int i = 0; i < OrderedKafkaConsumer.MAX_VERSION_TABLE_ENTRIES + 25; i++) {
            consumer.dispatch(record("k-" + i, 1L, offset++));
        }
        assertEquals(OrderedKafkaConsumer.MAX_VERSION_TABLE_ENTRIES, consumer.processedVersionTableSize(),
                "版本表必须 LRU 封顶（超出部分逐出最久未访问 key）");
        assertEquals(OrderedKafkaConsumer.MAX_VERSION_TABLE_ENTRIES + 25, consumer.handledCount(),
                "逐出不影响正常处理计数（首次见到一律处理）");
        assertEquals(25, consumer.versionTableEvictedCount(),
                "逐出静默不可接受：累计逐出数必须可观测（每次插入溢出逐出一条）");
    }

    @Test
    void evictedKeyShouldFallBackToFirstSeenSemantics() {
        OrderedKafkaConsumer consumer = consumer();
        consumer.dispatch(record("k-evict", 1L, 0));

        // 洪灌满仓：k-evict 为最旧条目，被 LRU 逐出
        long offset = 1;
        for (int i = 0; i < OrderedKafkaConsumer.MAX_VERSION_TABLE_ENTRIES; i++) {
            consumer.dispatch(record("flood-" + i, 1L, offset++));
        }
        long handledBefore = consumer.handledCount();
        long staleBefore = consumer.staleCount();

        consumer.dispatch(record("k-evict", 1L, offset));

        assertEquals(handledBefore + 1, consumer.handledCount(),
                "被逐出 key 的旧版本按「首次见到该 key 一律处理」回落处理（与重启清零语义一致）");
        assertEquals(staleBefore, consumer.staleCount(), "逐出后版本比对失效，不应计为丢弃");
    }

    @Test
    void retainedKeyShouldKeepVersionDedup() {
        OrderedKafkaConsumer consumer = consumer();
        // 留存 key 最后插入（访问序最新，洪灌不逐出）
        long offset = 0;
        for (int i = 0; i < OrderedKafkaConsumer.MAX_VERSION_TABLE_ENTRIES - 1; i++) {
            consumer.dispatch(record("flood-" + i, 1L, offset++));
        }
        consumer.dispatch(record("k-recent", 1L, offset++));
        assertEquals(OrderedKafkaConsumer.MAX_VERSION_TABLE_ENTRIES, consumer.processedVersionTableSize());

        long handledBefore = consumer.handledCount();
        long staleBefore = consumer.staleCount();
        consumer.dispatch(record("k-recent", 1L, offset));

        assertEquals(handledBefore, consumer.handledCount(), "留存 key 的旧版本/重复投递仍被挡下");
        assertEquals(staleBefore + 1, consumer.staleCount(), "留存 key 去重语义不变");
    }

    @Test
    void hotKeyShouldSurviveColdFlood() {
        OrderedKafkaConsumer consumer = consumer();
        consumer.dispatch(record("hot", 1L, 0));
        long offset = 1;
        for (int i = 0; i < OrderedKafkaConsumer.MAX_VERSION_TABLE_ENTRIES - 1; i++) {
            consumer.dispatch(record("cold-" + i, 1L, offset++));
        }
        // 热点访问刷新：版本推进（get+put 均刷新访问序）
        consumer.dispatch(record("hot", 2L, offset++));

        // 再次冷洪灌 MAX-1 个新 key：每次插入逐出最旧冷 key，热点留存
        for (int i = 0; i < OrderedKafkaConsumer.MAX_VERSION_TABLE_ENTRIES - 1; i++) {
            consumer.dispatch(record("cold2-" + i, 1L, offset++));
        }
        assertEquals(OrderedKafkaConsumer.MAX_VERSION_TABLE_ENTRIES, consumer.processedVersionTableSize());

        long handledBefore = consumer.handledCount();
        long staleBefore = consumer.staleCount();
        consumer.dispatch(record("hot", 2L, offset));

        assertEquals(handledBefore, consumer.handledCount(),
                "热点 key 经访问刷新留存，重复投递仍被版本表挡下（LRU 生效）");
        assertEquals(staleBefore + 1, consumer.staleCount());
    }
}
