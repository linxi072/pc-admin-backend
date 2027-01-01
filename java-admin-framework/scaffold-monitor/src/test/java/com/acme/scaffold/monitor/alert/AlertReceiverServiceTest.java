package com.acme.scaffold.monitor.alert;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 告警收件箱：并发入箱、容量裁剪与同 ID 去重回归。 */
class AlertReceiverServiceTest {

    @Test
    void concurrentSyntheticIngestWithSameIdShouldOnlyAcceptOnce() throws Exception {
        AlertReceiverService receiver = receiver(16);
        AlertInboxEntry entry = entry("dedup-1");
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return receiver.ingestSynthetic(entry);
                }));
            }
            start.countDown();
            int accepted = 0;
            for (Future<Integer> f : futures) {
                accepted += f.get(5, TimeUnit.SECONDS);
            }
            assertEquals(1, accepted, "同一告警 ID 并发注入只应入箱一次");
            assertEquals(1, receiver.inboxSize());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentReceiveShouldStayWithinCapacity() throws Exception {
        int capacity = 5;
        AlertReceiverService receiver = receiver(capacity);
        int threads = 8;
        int rounds = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < rounds; i++) {
                        receiver.receive(payload("alert-" + Thread.currentThread().getId() + "-" + i));
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
            assertTrue(receiver.inboxSize() <= capacity,
                    "并发裁剪后收件箱不得超过容量，实际=" + receiver.inboxSize());
            assertEquals(receiver.inboxSize(), receiver.inbox().size());
        } finally {
            pool.shutdownNow();
        }
    }

    private static AlertReceiverService receiver(int capacity) {
        AlertProperties props = new AlertProperties();
        props.setInboxCapacity(capacity);
        return new AlertReceiverService(props, e -> { });
    }

    private static AlertInboxEntry entry(String id) {
        return new AlertInboxEntry(id, Instant.now(), "firing", "cpu", "WARNING",
                "high cpu", "node-1", null, null);
    }

    private static AlertPayload payload(String name) {
        AlertPayload.Alert a = new AlertPayload.Alert();
        a.status = "firing";
        a.labels = java.util.Map.of("alertname", name, "severity", "WARNING");
        AlertPayload p = new AlertPayload();
        p.alerts = List.of(a);
        return p;
    }
}
