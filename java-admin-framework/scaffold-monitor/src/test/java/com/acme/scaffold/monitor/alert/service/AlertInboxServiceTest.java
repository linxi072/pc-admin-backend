package com.acme.scaffold.monitor.alert.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.monitor.alert.AlertInboxEntry;
import com.acme.scaffold.monitor.alert.AlertReceiverService;
import com.acme.scaffold.monitor.domain.AlertInboxItemView;
import com.acme.scaffold.monitor.domain.AlertInboxStatsView;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 告警收件箱运维查询服务回归：条件筛选（状态白名单、severity 归一）与
 * limit 按容量自适应钳制、汇总口径（总数=各桶之和，含 unknown 桶）、
 * 清空整体丢弃语义、不过滤时返回空列表而非 null。
 */
class AlertInboxServiceTest {

    private AlertReceiverService receiverService;
    private AlertInboxService inboxService;

    private static AlertInboxEntry entry(String name, String severity, String status, Instant at) {
        return new AlertInboxEntry("id-" + name, at, status, name, severity,
                "摘要-" + name, "host-1", "2026-12-01T00:00:00Z", null);
    }

    @BeforeEach
    void setUp() {
        receiverService = mock(AlertReceiverService.class);
        inboxService = new AlertInboxService(receiverService);
    }

    @Test
    void listShouldFilterByStatusAndClampLimitToCapacity() {
        when(receiverService.capacity()).thenReturn(3);
        when(receiverService.inbox()).thenReturn(List.of(
                entry("A", "critical", "firing", Instant.ofEpochMilli(3000)),
                entry("B", "warning", "resolved", Instant.ofEpochMilli(2000)),
                entry("C", "critical", "firing", Instant.ofEpochMilli(1000)),
                entry("D", "critical", "firing", Instant.ofEpochMilli(500))));

        // limit 为 null 默认 100，但按容量自适应钳到 3
        List<AlertInboxItemView> views = inboxService.list(null, "firing", null);

        assertEquals(3, views.size());
        assertEquals("A", views.get(0).name());
        assertEquals("C", views.get(1).name());
        assertEquals("D", views.get(2).name());
        assertEquals(3000L, views.get(0).receivedAtEpochMillis());
        assertEquals("firing", views.get(0).status());
        // 不做 severity 筛选时命中全部 firing
        assertEquals("critical", views.get(0).severity());
    }

    @Test
    void listShouldFilterBySeverityCaseInsensitively() {
        when(receiverService.capacity()).thenReturn(10);
        when(receiverService.inbox()).thenReturn(List.of(
                entry("A", "critical", "firing", Instant.now()),
                entry("B", "warning", "firing", Instant.now())));

        List<AlertInboxItemView> views = inboxService.list("CRITICAL", null, null);

        assertEquals(1, views.size());
        assertEquals("A", views.get(0).name());
    }

    @Test
    void listOnEmptyInboxShouldReturnEmptyListNotNull() {
        when(receiverService.capacity()).thenReturn(3);
        when(receiverService.inbox()).thenReturn(List.of());

        assertTrue(inboxService.list(null, null, null).isEmpty());
    }

    @Test
    void statsShouldAggregateWithUnknownSeverityBucket() {
        when(receiverService.capacity()).thenReturn(50);
        when(receiverService.inbox()).thenReturn(List.of(
                entry("A", "critical", "firing", Instant.ofEpochMilli(5000)),
                entry("B", "warning", "resolved", Instant.ofEpochMilli(4000)),
                entry("C", null, "firing", Instant.ofEpochMilli(3000))));

        AlertInboxStatsView stats = inboxService.stats();

        assertEquals(50, stats.capacity());
        assertEquals(3, stats.total());
        assertEquals(2, stats.firingCount());
        assertEquals(1, stats.resolvedCount());
        // severity 分布含 unknown 桶：总数 = 各桶之和
        assertEquals(3, stats.severityCounts().values().stream().mapToInt(Integer::intValue).sum());
        assertEquals(1, stats.severityCounts().get("critical"));
        assertEquals(1, stats.severityCounts().get("warning"));
        assertEquals(1, stats.severityCounts().get("unknown"));
        assertEquals(5000L, stats.mostRecentEpochMillis());
        assertEquals(3000L, stats.oldestRetainedEpochMillis());
    }

    @Test
    void clearShouldDelegateToReceiverAndReturnCount() {
        when(receiverService.clearInbox()).thenReturn(7);

        assertEquals(7, inboxService.clear());
        verify(receiverService).clearInbox();
    }
}
