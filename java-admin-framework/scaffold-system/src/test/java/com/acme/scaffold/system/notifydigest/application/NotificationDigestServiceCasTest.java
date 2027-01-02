package com.acme.scaffold.system.notifydigest.application;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 通知摘要 CAS 入队中 last_at 单调前进的回归。 */
class NotificationDigestServiceCasTest {

    @Test
    void monotonicLastAtNeverRegressesClaimMarker() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 28, 10, 0, 0, 500_000_000);
        LocalDateTime earlier = LocalDateTime.of(2026, 12, 28, 9, 59, 0);
        LocalDateTime later = LocalDateTime.of(2026, 12, 28, 10, 0, 1);

        assertEquals(now.truncatedTo(java.time.temporal.ChronoUnit.MILLIS),
                NotificationDigestService.monotonicLastAt(now, null));
        assertEquals(now.truncatedTo(java.time.temporal.ChronoUnit.MILLIS),
                NotificationDigestService.monotonicLastAt(now, earlier));
        assertEquals(later.plus(1, java.time.temporal.ChronoUnit.MILLIS),
                NotificationDigestService.monotonicLastAt(now, later));
        assertTrue(NotificationDigestService.monotonicLastAt(now, later).isAfter(later));
    }
}
