package com.acme.scaffold.kafka.monitor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.acme.scaffold.kafka.consumer.domain.model.PoisonMessage;
import com.acme.scaffold.kafka.consumer.service.InMemoryPoisonMessageStore;
import com.acme.scaffold.kafka.consumer.service.OrderedKafkaConsumer;
import com.acme.scaffold.kafka.consumer.service.PoisonMessageStore;
import com.acme.scaffold.kafka.monitor.domain.KafkaConsumerStatusView;
import com.acme.scaffold.kafka.monitor.domain.KafkaPoisonBatchResultView;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 监控面 ↔ 死信存储解耦回归：消费容器未启用/停止期间（enabled 门禁关闭或 Bean 缺失），
 * 落库死信仍可查看（status 的 poisonPending 照实上报）、可单条/批量补偿（存储直连）。
 * 运行态指标缺失归零，容器在场时优先走容器快照与补偿（连带清内存计数）。
 */
class KafkaMonitorServiceStoreFallbackTest {

    private static PoisonMessage poison(String id, String key, long offset) {
        return new PoisonMessage(id, "t", 0, offset, key, "{}", 3,
                "java.lang.IllegalStateException: boom", System.currentTimeMillis());
    }

    @SuppressWarnings("unchecked")
    private static KafkaMonitorService service(OrderedKafkaConsumer consumer, PoisonMessageStore store) {
        ObjectProvider<OrderedKafkaConsumer> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(consumer);
        ObjectProvider<PoisonMessageStore> storeProvider = mock(ObjectProvider.class);
        when(storeProvider.getIfAvailable()).thenReturn(store);
        return new KafkaMonitorService(provider, storeProvider);
    }

    @Test
    void listPoisonShouldFallBackToStoreWhenConsumerAbsent() {
        InMemoryPoisonMessageStore store = new InMemoryPoisonMessageStore();
        store.save(poison("p-1", "k-1", 1));
        store.save(poison("p-2", "k-2", 2));
        KafkaMonitorService service = service(null, store);

        var page = service.listPoison(1, 10, null);

        assertEquals(2, page.total(), "容器未启用时历史死信仍可查看（落库不随重启清零）");
        assertEquals("p-2", page.records().get(0).id(), "按判定时间倒序（最新在前）");
        assertEquals(1, service.listPoison(1, 10, "k-1").total(), "key 过滤在回退路径同样生效");
    }

    @Test
    void statusShouldReportPendingFromStoreWhenConsumerAbsent() {
        InMemoryPoisonMessageStore store = new InMemoryPoisonMessageStore();
        store.save(poison("p-1", "k-1", 1));
        store.save(poison("p-2", "k-2", 2));
        KafkaMonitorService service = service(null, store);

        KafkaConsumerStatusView status = service.status();

        assertFalse(status.enabled());
        assertFalse(status.running());
        assertEquals(0L, status.handledCount());
        assertEquals(2, status.poisonPending(), "待补偿数照实上报落库历史存量（不再绑死容器 Bean）");
        assertEquals(0, status.versionTableSize());
    }

    @Test
    void retryAndDiscardShouldRemoveViaStoreWhenConsumerAbsent() {
        InMemoryPoisonMessageStore store = new InMemoryPoisonMessageStore();
        store.save(poison("p-1", "k-1", 1));
        store.save(poison("p-2", "k-2", 2));
        KafkaMonitorService service = service(null, store);

        assertTrue(service.retry("p-1"), "容器不在场时重试=存储直连移除（内存计数本就为空）");
        assertTrue(service.discard("p-2"));
        assertFalse(service.retry("p-1"), "已移除的条目再次补偿返回 false");
        assertEquals(0, store.size());
    }

    @Test
    void batchShouldCompensateViaStoreWhenConsumerAbsent() {
        InMemoryPoisonMessageStore store = new InMemoryPoisonMessageStore();
        store.save(poison("p-1", "k-1", 1));
        store.save(poison("p-2", "k-2", 2));
        KafkaMonitorService service = service(null, store);

        KafkaPoisonBatchResultView result = service.discardBatch(List.of("p-1", "p-2", "p-missing"));

        assertEquals(3, result.requested());
        assertEquals(2, result.succeeded(), "批量补偿在容器未启用时经存储直连逐条移除");
        assertEquals(0, store.size());
    }

    @Test
    void bothAbsentShouldReturnEmptyAndFalse() {
        KafkaMonitorService service = service(null, null);

        assertEquals(0, service.listPoison(1, 10, null).total(), "存储未装配时列表为空");
        assertEquals(0, service.status().poisonPending());
        assertFalse(service.retry("p-1"));
        assertFalse(service.discard("p-1"));
    }

    @Test
    void consumerPresentShouldTakePrecedence() {
        InMemoryPoisonMessageStore store = new InMemoryPoisonMessageStore();
        store.save(poison("store-only", "k-1", 9));
        OrderedKafkaConsumer consumer = mock(OrderedKafkaConsumer.class);
        when(consumer.poisonEntries()).thenReturn(List.of(poison("from-consumer", "k-2", 8)));
        when(consumer.retryPoison("from-consumer")).thenReturn(true);
        KafkaMonitorService service = service(consumer, store);

        assertEquals(1, service.listPoison(1, 10, null).total(), "容器在场走容器快照");
        assertEquals("from-consumer", service.listPoison(1, 10, null).records().get(0).id());
        assertTrue(service.retry("from-consumer"), "容器在场时补偿走容器（连带清内存计数）");
        assertEquals(1, store.size(), "容器在场的补偿不旁路存储");
    }
}
