package com.acme.scaffold.kafka.monitor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.kafka.consumer.service.OrderedKafkaConsumer;
import com.acme.scaffold.kafka.consumer.service.PoisonMessageStore;
import com.acme.scaffold.kafka.monitor.domain.KafkaPoisonBatchResultView;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 死信批量补偿回归：去重保序、成功计数、参数校验（空/空白/超上限 400），
 * 未启用消费容器的降级口径（requested 照实、succeeded=0）。
 */
class KafkaMonitorServiceBatchTest {

    @SuppressWarnings("unchecked")
    private static KafkaMonitorService serviceWith(OrderedKafkaConsumer consumer, PoisonMessageStore store) {
        ObjectProvider<OrderedKafkaConsumer> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(consumer);
        ObjectProvider<PoisonMessageStore> storeProvider = mock(ObjectProvider.class);
        when(storeProvider.getIfAvailable()).thenReturn(store);
        return new KafkaMonitorService(provider, storeProvider);
    }

    @Test
    void retryBatchShouldDedupeAndCountSucceeded() {
        OrderedKafkaConsumer consumer = mock(OrderedKafkaConsumer.class);
        when(consumer.retryPoison("a")).thenReturn(true);
        KafkaMonitorService service = serviceWith(consumer, null);

        KafkaPoisonBatchResultView result = service.retryBatch(new ArrayList<>(List.of("a", "b", "a")));

        assertEquals(2, result.requested(), "重复勾选的 ID 去重后计数");
        assertEquals(1, result.succeeded(), "不存在的 ID 静默跳过，仅计成功数");
        verify(consumer, times(1)).retryPoison("a");
        verify(consumer, times(1)).retryPoison("b");
    }

    @Test
    void discardBatchShouldLoopDiscard() {
        OrderedKafkaConsumer consumer = mock(OrderedKafkaConsumer.class);
        when(consumer.discardPoison("p-1")).thenReturn(true);
        when(consumer.discardPoison("p-2")).thenReturn(true);
        KafkaMonitorService service = serviceWith(consumer, null);

        KafkaPoisonBatchResultView result = service.discardBatch(List.of("p-1", "p-2", "p-missing"));

        assertEquals(3, result.requested());
        assertEquals(2, result.succeeded());
    }

    @Test
    void blankIdShouldRejectWithoutTouchingConsumer() {
        OrderedKafkaConsumer consumer = mock(OrderedKafkaConsumer.class);
        KafkaMonitorService service = serviceWith(consumer, null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.retryBatch(List.of("a", " ")));

        assertTrue(ex.getMessage().contains("不能为空"));
        verify(consumer, times(0)).retryPoison("a");
    }

    @Test
    void emptyOrNullListShouldReject() {
        KafkaMonitorService service = serviceWith(mock(OrderedKafkaConsumer.class), null);

        assertThrows(BusinessException.class, () -> service.retryBatch(List.of()));
        assertThrows(BusinessException.class, () -> service.discardBatch(null));
    }

    @Test
    void overCapShouldRejectWithLimitHint() {
        KafkaMonitorService service = serviceWith(mock(OrderedKafkaConsumer.class), null);

        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i <= KafkaMonitorService.MAX_BATCH_IDS; i++) {
            tooMany.add("id-" + i);
        }
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.retryBatch(tooMany));

        assertTrue(ex.getMessage().contains(String.valueOf(KafkaMonitorService.MAX_BATCH_IDS)),
                "错误信息必须提示单次上限");
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<PoisonMessageStore> storeProviderNull() {
        ObjectProvider<PoisonMessageStore> storeProvider = mock(ObjectProvider.class);
        when(storeProvider.getIfAvailable()).thenReturn(null);
        return storeProvider;
    }

    @Test
    void consumerAbsentShouldCountZeroSucceeded() {
        ObjectProvider<OrderedKafkaConsumer> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        KafkaMonitorService service = new KafkaMonitorService(provider, storeProviderNull());

        KafkaPoisonBatchResultView result = service.retryBatch(List.of("a", "b"));

        assertEquals(2, result.requested(), "未启用消费容器时请求数照实返回");
        assertEquals(0, result.succeeded(), "未启用消费容器时全部计为未成功（降级态，与单条口径一致）");
    }
}
