package com.acme.scaffold.common.event.replication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.event.DomainEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** 跨区域复制总线单测（E7）：拓扑扇出、幂等去重、零回归默认、统计、FIFO 有界与并发登记原子性。 */
class ReplicationBusTest {

    private static final class TestEvent extends DomainEvent {
        TestEvent(Long tenantId) {
            super(tenantId, "test");
        }
    }

    /** 受控 eventId 的事件（FIFO 淘汰/窗口测试用）。 */
    private static final class FixedIdEvent extends DomainEvent {
        private final String id;

        FixedIdEvent(String id) {
            super(1L, "test");
            this.id = id;
        }

        @Override
        public String getEventId() {
            return id;
        }
    }

    @Test
    void shouldFanOutToOnlinePeersExcludingSource() {
        List<String> delivered = new ArrayList<>();
        ReplicationBus bus = new ReplicationBus();
        bus.configure(new ReplicationTopology(new java.util.LinkedHashMap<>(Map.of(
                "a", true, "b", true, "c", false))));
        bus.register((env, unit) -> delivered.add(unit));

        assertEquals(List.of("b"), bus.replicate(new TestEvent(1L), "a", 1)); // c 离线，仅 b
        assertEquals(List.of("a"), bus.replicate(new TestEvent(2L), "b", 2));
        assertEquals(List.of("b", "a"), delivered);
        assertEquals(2, bus.stats().replicated());
    }

    @Test
    void shouldDeduplicateByEventId() {
        List<String> delivered = new ArrayList<>();
        ReplicationBus bus = new ReplicationBus();
        bus.configure(new ReplicationTopology(Map.of("a", true, "b", true)));
        bus.register((env, unit) -> delivered.add(env.eventId() + "->" + unit));

        TestEvent event = new TestEvent(1L);
        assertEquals(List.of("b"), bus.replicate(event, "a", 1));
        assertTrue(bus.replicate(event, "a", 1).isEmpty()); // 重复 eventId 不重投

        assertEquals(1, delivered.size());
        assertEquals(1, bus.stats().duplicates());
        assertEquals(1, bus.stats().replicated());
    }

    @Test
    void shouldBeNoOpWithoutTargetsOrTopology() {
        ReplicationBus bus = new ReplicationBus();
        TestEvent event = new TestEvent(1L);
        assertTrue(bus.replicate(event, "a", 1).isEmpty());
        assertEquals(0, bus.stats().replicated());
        assertEquals(1, bus.stats().trackedEvents());
    }

    @Test
    void shouldSkipOfflineAndUnknownUnits() {
        ReplicationTopology topology = new ReplicationTopology(Map.of("a", true, "b", false));
        assertTrue(topology.isOnline("a"));
        assertFalse(topology.isOnline("b"));
        assertFalse(topology.isOnline("unknown"));
        assertEquals(List.of("a"), topology.targetsFrom("b"));
        assertTrue(topology.targetsFrom("a").isEmpty());
    }

    @Test
    void shouldEvictOldestEventFirstWhenDedupeTableFull() {
        ReplicationBus bus = new ReplicationBus();
        bus.configure(new ReplicationTopology(Map.of("a", true, "b", true)));
        for (int i = 0; i <= ReplicationBus.MAX_SEEN; i++) {
            bus.replicate(new FixedIdEvent("e" + i), "a", i);
        }
        assertEquals(ReplicationBus.MAX_SEEN, bus.stats().trackedEvents());

        // 超出上限，最旧事件（e0）已被 FIFO 淘汰：重放按新事件处理（不重复计数、重新登记）
        assertFalse(bus.replicate(new FixedIdEvent("e0"), "a", 1).isEmpty());
        assertEquals(0, bus.stats().duplicates());
        assertEquals(ReplicationBus.MAX_SEEN, bus.stats().trackedEvents(), "新登记挤出下一个最旧事件");

        // 最新事件仍在幂等窗口内：重放按重复处理
        assertTrue(bus.replicate(new FixedIdEvent("e" + (ReplicationBus.MAX_SEEN - 1)), "a", 1).isEmpty());
        assertEquals(1, bus.stats().duplicates());

        // 窗口内（未达上限）事件重放始终去重
        assertTrue(bus.replicate(new FixedIdEvent("e100"), "a", 1).isEmpty());
    }

    @Test
    void concurrentReplicateOfSameEventIdShouldDeliverExactlyOnce() throws Exception {
        ReplicationBus bus = new ReplicationBus();
        bus.configure(new ReplicationTopology(Map.of("a", true, "b", true)));
        AtomicInteger delivered = new AtomicInteger();
        bus.register((env, unit) -> delivered.incrementAndGet());

        int threads = 16;
        int attemptsPerThread = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        TestEvent event = new TestEvent(1L);
        for (int t = 0; t < threads; t++) {
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < attemptsPerThread; i++) {
                        bus.replicate(event, "a", 1);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));

        assertEquals(1, delivered.get(), "并发重复登记必须原子：仅首个线程扇出");
        assertEquals(threads * attemptsPerThread - 1, bus.stats().duplicates());
        assertEquals(1, bus.stats().replicated());
    }
}
