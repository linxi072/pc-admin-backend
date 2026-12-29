package com.acme.scaffold.realtime.gateway;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 上下行序号空间隔离回归。 */
class SessionTest {

    @Test
    void uplinkAndDownlinkSequencesAreIndependent() {
        ConnChannel channel = new ConnChannel() {
            @Override public String connId() { return "c1"; }
            @Override public String userId() { return "u1"; }
            @Override public void writeFrame(byte[] frame) { }
            @Override public void close(int code, String reason) { }
            @Override public boolean isActive() { return true; }
            @Override public int inflight() { return 0; }
            @Override public long droppedCount() { return 0; }
            @Override public void markDroppedOldest() { }
            @Override public int closeCode() { return -1; }
        };
        Session session = new Session("c1", "u1", 1L, 1_000L, channel, new RateLimiter() {
            @Override public boolean tryAcquire(String key, int max, int windowSeconds) { return true; }
            @Override public boolean tryAcquire(String key, int max, int windowSeconds, long nowMillis) { return true; }
            @Override public int currentCount(String key) { return 0; }
        });

        assertEquals(1L, session.nextUplinkSeq());
        assertEquals(2L, session.nextUplinkSeq());
        assertEquals(1L, session.peekNextSeq(), "上行发送不得消耗下行序号");
        assertEquals(1L, session.nextSeq());
        assertEquals(3L, session.nextUplinkSeq());
        assertEquals(2L, session.nextSeq());
    }
}
