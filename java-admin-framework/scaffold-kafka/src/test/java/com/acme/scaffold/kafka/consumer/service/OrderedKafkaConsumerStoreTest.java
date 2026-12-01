package com.acme.scaffold.kafka.consumer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.kafka.consumer.domain.model.KafkaOrderedConsumerProperties;
import com.acme.scaffold.kafka.consumer.domain.model.OrderedRecord;
import com.acme.scaffold.kafka.consumer.domain.model.PoisonMessage;
import com.acme.scaffold.kafka.consumer.domain.repository.RecordSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 消费容器 ↔ 死信存储端口委派回归：容量封顶判断、入存失败兜底（计数不中断消费）、
 * 快照/补偿按端口转发，位点计数与版本表清除依赖 remove 返回的元数据。
 */
class OrderedKafkaConsumerStoreTest {

    /** 录制型假实现：save 可编程失败，remove 返回预登记记录。 */
    private static final class RecordingStore implements PoisonMessageStore {
        final List<PoisonMessage> saved = new ArrayList<>();
        final List<String> removed = new ArrayList<>();
        boolean failSave;
        PoisonMessage removalResult;

        @Override
        public boolean save(PoisonMessage poison) {
            if (failSave) {
                return false;
            }
            saved.add(poison);
            return true;
        }

        @Override
        public PoisonMessage remove(String id) {
            removed.add(id);
            return removalResult;
        }

        @Override
        public List<PoisonMessage> findAll() {
            return List.copyOf(saved);
        }

        @Override
        public int size() {
            return saved.size();
        }
    }

    private static final OrderedRecordHandler ALWAYS_FAIL =
            record -> { throw new IllegalStateException("boom"); };

    private static OrderedKafkaConsumer consumer(PoisonMessageStore store) {
        RecordSource source = new RecordSource() {
            @Override
            public List<OrderedRecord> poll(Duration timeout) {
                return List.of();
            }

            @Override
            public void commitSync() {
            }
        };
        return new OrderedKafkaConsumer(source, ALWAYS_FAIL,
                new KafkaOrderedConsumerProperties(true, "b:9092", "g", "t", null, 0), store);
    }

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
    void poisonShouldDelegateToStore() {
        RecordingStore store = new RecordingStore();
        OrderedKafkaConsumer consumer = consumer(store);

        for (int i = 0; i < 3; i++) {
            failDispatch(consumer, record(7));
        }

        assertEquals(1, store.saved.size(), "达到毒阈值判定入存一次");
        PoisonMessage poison = store.saved.get(0);
        assertEquals("t", poison.topic());
        assertEquals(0, poison.partition());
        assertEquals(7L, poison.offset());
        assertEquals(3, poison.attempts());
        assertTrue(poison.lastError().contains("boom"));
        assertEquals(1, consumer.poisonStoreSize(), "size 委派端口");
        assertEquals(1, consumer.poisonEntries().size(), "快照委派 findAll");
        assertEquals(poison, consumer.poisonEntries().get(0));
        assertEquals(1, consumer.poisonCount(), "毒判定计数与入存无关");
    }

    @Test
    void saveFailureShouldOnlyCountAndNotBreakConsumer() {
        RecordingStore store = new RecordingStore();
        store.failSave = true;
        OrderedKafkaConsumer consumer = consumer(store);

        for (int i = 0; i < 3; i++) {
            failDispatch(consumer, record(7));
        }

        assertTrue(store.saved.isEmpty());
        assertEquals(1, consumer.poisonCount(), "入存失败仍计毒判定数");
        assertEquals(0, consumer.poisonStoreSize());
        // 存储降级不放大故障：消费循环继续（此处 dispatch 可正常再次驱动即已验证不中断）
        failDispatch(consumer, record(8));
        assertEquals(0, store.saved.size());
    }

    @Test
    void capacityCapShouldUseStoreSize() {
        RecordingStore store = new RecordingStore();
        // 预置满仓（不经理 save，直接灌入录制表）
        for (int i = 0; i < OrderedKafkaConsumer.MAX_POISON_ENTRIES; i++) {
            store.saved.add(new PoisonMessage("pre-" + i, "t", 0, i, null, "", 3, "x", 0L));
        }
        OrderedKafkaConsumer consumer = consumer(store);

        for (int i = 0; i < 3; i++) {
            failDispatch(consumer, record(999));
        }

        assertEquals(OrderedKafkaConsumer.MAX_POISON_ENTRIES, store.saved.size(),
                "满仓后新毒消息仅计数不入存");
        assertEquals(1, consumer.poisonCount());
    }

    @Test
    void retryShouldUseRemovedMetadataToClearSiteAndVersion() {
        RecordingStore store = new RecordingStore();
        OrderedKafkaConsumer consumer = consumer(store);

        for (int i = 0; i < 3; i++) {
            failDispatch(consumer, record(7));
        }
        assertEquals(1, consumer.trackedSiteCount(), "已毒位点计数保留（防重复处理）");

        // 未登记移除结果：视为不存在
        assertFalse(consumer.retryPoison(store.saved.get(0).id()));
        assertEquals(1, consumer.trackedSiteCount(), "remove 返回 null 时不得清除位点计数");

        // 登记移除结果：按元数据清除位点计数
        String poisonId = store.saved.get(0).id();
        store.removalResult = store.saved.get(0);
        assertTrue(consumer.retryPoison(poisonId));
        assertEquals(0, consumer.trackedSiteCount(), "补偿须按 remove 返回的位点元数据清计数");
        assertEquals(List.of(poisonId, poisonId), store.removed,
                "两次调用（未登记/已登记移除结果）均按端口转发");
    }

    @Test
    void discardShouldDelegateRemove() {
        RecordingStore store = new RecordingStore();
        OrderedKafkaConsumer consumer = consumer(store);

        assertFalse(consumer.discardPoison("nope"));
        store.removalResult = new PoisonMessage("p-1", "t", 0, 1L, null, "", 3, "x", 0L);
        assertTrue(consumer.discardPoison("p-1"));
        assertEquals(List.of("nope", "p-1"), store.removed);
    }
}
