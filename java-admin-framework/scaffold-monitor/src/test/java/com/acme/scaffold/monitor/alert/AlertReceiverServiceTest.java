package com.acme.scaffold.monitor.alert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 告警接收服务回归：Alertmanager webhook 入箱（标签/注解映射、最新在前）、
 * null 元素防御、环形裁剪（容量下限钳 1 防配置误填 CPU 空转）、
 * 合成告警注入与事件发布共用同一收件箱、一键清空语义。
 */
class AlertReceiverServiceTest {

    private ApplicationEventPublisher eventPublisher;
    private AlertReceiverService receiver;

    private static AlertPayload payload(AlertPayload.Alert... alerts) {
        AlertPayload p = new AlertPayload();
        p.status = "firing";
        p.alerts = List.of(alerts);
        return p;
    }

    private static AlertPayload.Alert alert(String alertname, String severity, String status) {
        AlertPayload.Alert a = new AlertPayload.Alert();
        a.status = status;
        a.labels = Map.of("alertname", alertname, "severity", severity, "instance", "host-1");
        a.annotations = Map.of("summary", "CPU 使用率过高");
        a.startsAt = "2026-12-01T00:00:00Z";
        return a;
    }

    private static AlertInboxEntry entry(String name, String severity, String status) {
        return new AlertInboxEntry("id-" + name, Instant.now(), status, name, severity,
                "摘要", "host-1", "2026-12-01T00:00:00Z", null);
    }

    @BeforeEach
    void setUp() {
        eventPublisher = mock(ApplicationEventPublisher.class);
        AlertProperties props = new AlertProperties();
        props.setInboxCapacity(50);
        receiver = new AlertReceiverService(props, eventPublisher);
    }

    @Test
    void receiveNullOrBlankPayloadShouldReturnZeroWithoutEvent() {
        assertEquals(0, receiver.receive(null));
        AlertPayload empty = new AlertPayload();
        empty.alerts = List.of();
        assertEquals(0, receiver.receive(empty));
        assertEquals(0, receiver.inboxSize());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void receiveShouldMapLabelsAndAnnotationsAndPublishEvent() {
        int count = receiver.receive(payload(
                alert("HighCpu", "critical", "firing"),
                alert("DiskFull", "warning", "firing")));

        assertEquals(2, count);
        assertEquals(2, receiver.inboxSize());
        // 最新在前（addFirst）
        List<AlertInboxEntry> inbox = receiver.inbox();
        assertEquals("DiskFull", inbox.get(0).getName());
        assertEquals("HighCpu", inbox.get(1).getName());
        assertEquals("warning", inbox.get(0).getSeverity());
        assertEquals("critical", inbox.get(1).getSeverity());
        assertEquals("CPU 使用率过高", inbox.get(0).getSummary());
        assertEquals("host-1", inbox.get(0).getInstance());
        assertEquals("firing", inbox.get(0).getStatus());
        assertEquals("2026-12-01T00:00:00Z", inbox.get(0).getStartsAt());
        assertTrue(inbox.get(0).getId().length() > 0);

        ArgumentCaptor<AlertReceivedEvent> captor = ArgumentCaptor.forClass(AlertReceivedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertEquals(2, captor.getValue().getEntries().size());
    }

    @Test
    void nullAlertElementShouldBeSkippedWithoutBreakingReceive() {
        // Alertmanager 或伪造请求可能下发 null 元素：跳过而非 NPE 500
        AlertPayload p = new AlertPayload();
        p.status = "firing";
        p.alerts = new java.util.ArrayList<>();
        p.alerts.add(null);
        p.alerts.add(alert("HighCpu", "critical", "firing"));

        assertEquals(1, receiver.receive(p));
        assertEquals(1, receiver.inboxSize());
        assertEquals("HighCpu", receiver.inbox().get(0).getName());
    }

    @Test
    void inboxShouldTrimToCapacityWithOldestDropped() {
        AlertProperties props = new AlertProperties();
        props.setInboxCapacity(2);
        AlertReceiverService small = new AlertReceiverService(props, eventPublisher);

        small.receive(payload(alert("A", "critical", "firing")));
        small.receive(payload(alert("B", "critical", "firing")));
        small.receive(payload(alert("C", "critical", "firing")));

        assertEquals(2, small.inboxSize());
        // 环形裁剪：最旧的 A 被挤出，保留 B、C（最新在前）
        assertEquals("C", small.inbox().get(0).getName());
        assertEquals("B", small.inbox().get(1).getName());
    }

    @Test
    void capacityShouldBeClampedToOneWhenConfiguredTooSmall() {
        // 容量 <=0 时裁剪循环会因队列恒空而永不退出（CPU 空转），配置误填须钳制
        AlertProperties props = new AlertProperties();
        props.setInboxCapacity(0);
        AlertReceiverService clamped = new AlertReceiverService(props, eventPublisher);

        assertEquals(1, clamped.capacity());
        clamped.receive(payload(alert("A", "critical", "firing"), alert("B", "warning", "firing")));
        assertEquals(1, clamped.inboxSize());
        assertEquals("B", clamped.inbox().get(0).getName());
    }

    @Test
    void ingestSyntheticShouldShareInboxAndEventStream() {
        assertEquals(0, receiver.ingestSynthetic(null));
        verify(eventPublisher, never()).publishEvent(any());

        assertEquals(1, receiver.ingestSynthetic(entry("RuleHit", "warning", "firing")));

        assertEquals(1, receiver.inboxSize());
        assertEquals("RuleHit", receiver.inbox().get(0).getName());
        ArgumentCaptor<AlertReceivedEvent> captor = ArgumentCaptor.forClass(AlertReceivedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertEquals(1, captor.getValue().getEntries().size());
    }

    @Test
    void clearInboxShouldReturnClearedCountAndResetWindow() {
        receiver.receive(payload(alert("A", "critical", "firing")));
        receiver.receive(payload(alert("B", "critical", "firing")));

        assertEquals(2, receiver.clearInbox());
        assertEquals(0, receiver.inboxSize());
        // 清空只丢弃当前窗口快照，不影响后续接收
        assertEquals(1, receiver.receive(payload(alert("C", "critical", "firing"))));
        assertEquals(1, receiver.inboxSize());
    }

    @Test
    void inboxSnapshotShouldNotExposeInternalDeque() {
        receiver.receive(payload(alert("A", "critical", "firing")));
        List<AlertInboxEntry> snapshot = receiver.inbox();
        snapshot.clear();
        // inbox() 返回副本：外部改动不触碰接收线程的在途状态
        assertEquals(1, receiver.inboxSize());
    }
}
