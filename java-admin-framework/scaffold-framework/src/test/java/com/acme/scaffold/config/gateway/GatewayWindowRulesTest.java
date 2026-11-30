package com.acme.scaffold.config.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** 网关固定窗口对齐纯规则回归：窗口长度归一与起点对齐（防取模除零）。 */
class GatewayWindowRulesTest {

    @Test
    void windowMillisShouldNormalizeNonPositiveTo1s() {
        assertEquals(60_000L, GatewayWindowRules.windowMillis(60));
        assertEquals(1_000L, GatewayWindowRules.windowMillis(1));
        assertEquals(1_000L, GatewayWindowRules.windowMillis(0), "非正数归一为 1 秒，避免取模除零");
        assertEquals(1_000L, GatewayWindowRules.windowMillis(-30));
    }

    @Test
    void windowStartShouldAlignToWindowMultiple() {
        // 123456ms → 10s 窗口起点 120000ms
        assertEquals(120_000L, GatewayWindowRules.windowStart(123_456L, 10));
        // 恰为窗口整数倍时起点即自身
        assertEquals(120_000L, GatewayWindowRules.windowStart(120_000L, 10));
        // 1s 窗口：毫秒级对齐
        assertEquals(123_000L, GatewayWindowRules.windowStart(123_456L, 1));
        assertEquals(123_000L, GatewayWindowRules.windowStart(123_456L, 0), "0 秒归一为 1s 窗口后同样按秒对齐");
    }
}
