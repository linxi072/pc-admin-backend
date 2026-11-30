package com.acme.scaffold.system.online.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 在线会话纯规则回归：展示状态优先级（RESTRICTED > IDLE > ONLINE）与心跳节流边界。 */
class OnlineSessionRulesTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0, 0);
    private static final Duration IDLE_THRESHOLD = Duration.ofMinutes(30);

    @Test
    void restrictedShouldHaveHighestPriority() {
        assertEquals("RESTRICTED", OnlineSessionRules.displayStatus(
                NOW.minusHours(1), true, IDLE_THRESHOLD, NOW),
                "被限制用户即使会话存活也标记已限制");
        assertEquals("RESTRICTED", OnlineSessionRules.displayStatus(
                NOW, true, IDLE_THRESHOLD, NOW), "刚活跃仍以限制态优先");
    }

    @Test
    void nullLastActiveShouldDisplayOnline() {
        assertEquals("ONLINE", OnlineSessionRules.displayStatus(
                null, false, IDLE_THRESHOLD, NOW));
    }

    @Test
    void idleShouldTriggerOnlyBeyondThreshold() {
        assertEquals("IDLE", OnlineSessionRules.displayStatus(
                NOW.minusMinutes(31), false, IDLE_THRESHOLD, NOW));
        // 恰在阈值上：严格大于才判空闲（与比较器语义一致）
        assertEquals("ONLINE", OnlineSessionRules.displayStatus(
                NOW.minusMinutes(30), false, IDLE_THRESHOLD, NOW));
        assertEquals("ONLINE", OnlineSessionRules.displayStatus(
                NOW.minusSeconds(1), false, IDLE_THRESHOLD, NOW));
    }

    @Test
    void heartbeatShouldThrottleWithinInterval() {
        long interval = OnlineSessionRules.DEFAULT_HEARTBEAT_INTERVAL.toMillis();
        assertTrue(OnlineSessionRules.heartbeatDue(60_000L, 0L, interval), "间隔到点写库");
        assertTrue(OnlineSessionRules.heartbeatDue(61_000L, 1_000L, interval));
        assertFalse(OnlineSessionRules.heartbeatDue(59_999L, 0L, interval),
                "不足一个间隔跳过写库（节流）");
        assertTrue(OnlineSessionRules.heartbeatDue(60_000L, 0L, 60_000L), "恰等于间隔视为到点");
    }
}
