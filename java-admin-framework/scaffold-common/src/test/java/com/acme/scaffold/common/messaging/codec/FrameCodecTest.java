package com.acme.scaffold.common.messaging.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.messaging.domain.Envelope;
import com.acme.scaffold.common.messaging.domain.MsgType;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** 数据帧编解码回归：Envelope 往返（含/缺省 traceId）、UTF-8 载荷与协议防御拒绝。 */
class FrameCodecTest {

    private static Envelope envelope(long seq, String traceId, byte[] payload) {
        return new Envelope(seq, "msg-0001", MsgType.DATA, "user:42", payload,
                1_700_000_000_123L, traceId);
    }

    @Test
    void frameShouldRoundTripWithoutTraceId() {
        byte[] payload = "你好，世界".getBytes(StandardCharsets.UTF_8);
        Envelope original = envelope(42L, "", payload);
        Envelope decoded = FrameCodec.decode(FrameCodec.encode(original));
        assertEquals(42L, decoded.seq());
        assertEquals("msg-0001", decoded.msgId());
        assertEquals(MsgType.DATA, decoded.type());
        assertEquals("user:42", decoded.key());
        assertEquals(1_700_000_000_123L, decoded.timestamp());
        assertEquals("", decoded.traceId(), "traceId 缺省编解码对称");
        assertEquals(new String(payload, StandardCharsets.UTF_8),
                new String(decoded.payload(), StandardCharsets.UTF_8), "UTF-8 载荷无损往返");
    }

    @Test
    void frameShouldRoundTripWithTraceId() {
        byte[] payload = new byte[]{0x00, 0x01, (byte) 0xFF};
        Envelope original = envelope(0L, "trace-abc-123", payload);
        byte[] frame = FrameCodec.encode(original);
        assertEquals(FrameCodec.FLAG_HAS_TRACE_ID, frame[3] & 0xFF, "flags bit0 标记携带 traceId");
        Envelope decoded = FrameCodec.decode(frame);
        assertEquals("trace-abc-123", decoded.traceId());
        assertEquals(0L, decoded.seq(), "seq=0 为未分配水位，合法");
    }

    @Test
    void frameHeaderShouldMatchProtocol() {
        byte[] frame = FrameCodec.encode(envelope(7L, "", "hi".getBytes(StandardCharsets.UTF_8)));
        assertEquals(FrameCodec.MAGIC, frame[0] & 0xFF, "魔数 'W'");
        assertEquals(FrameCodec.VERSION, frame[1] & 0xFF);
        assertEquals(MsgType.DATA.code(), frame[2] & 0xFF);
        assertEquals(0, frame[3] & 0xFF, "无 traceId 时 flags 为 0");
    }

    @Test
    void decodeShouldRejectOversizedPayloadDeclaration() {
        // 构造 payloadLen 声明为 2MB+1 的帧头（仅 8 字节，无实体）：协议防御拒绝
        byte[] frame = new byte[]{(byte) FrameCodec.MAGIC, (byte) FrameCodec.VERSION,
                (byte) MsgType.DATA.code(), 0x00,
                (byte) 0x81, (byte) 0x80, (byte) 0x80, (byte) 0x08};
        CorruptFrameException ex = assertThrows(CorruptFrameException.class,
                () -> FrameCodec.decode(frame));
        assertTrue(ex.getMessage().contains("payload 长度越界"), "上限 1MB 防恶意大帧");
    }

    @Test
    void decodeShouldRejectBadMagicOrVersion() {
        byte[] frame = FrameCodec.encode(envelope(1L, "", "x".getBytes(StandardCharsets.UTF_8)));
        byte[] badMagic = frame.clone();
        badMagic[0] = 0x00;
        assertThrows(CorruptFrameException.class, () -> FrameCodec.decode(badMagic));
        byte[] badVersion = frame.clone();
        badVersion[1] = 0x02;
        assertThrows(CorruptFrameException.class, () -> FrameCodec.decode(badVersion));
    }

    @Test
    void looksCompleteShouldPrecheckFrameHeader() {
        byte[] frame = FrameCodec.encode(envelope(1L, "", "x".getBytes(StandardCharsets.UTF_8)));
        assertTrue(FrameCodec.looksComplete(frame));
        assertFalse(FrameCodec.looksComplete(null));
        assertFalse(FrameCodec.looksComplete(new byte[]{(byte) FrameCodec.MAGIC, 0x01, 0x01}),
                "不足 4 字节");
        byte[] badMagic = frame.clone();
        badMagic[0] = 0x00;
        assertFalse(FrameCodec.looksComplete(badMagic));
    }
}
