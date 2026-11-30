package com.acme.scaffold.common.messaging.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.messaging.domain.MsgType;
import org.junit.jupiter.api.Test;

/** 控制帧编解码回归：ACK/PING/PONG 三语义、zigzag seq 往返与协议防御拒绝。 */
class ControlCodecTest {

    @Test
    void ackFrameShouldRoundTripThroughZigZag() {
        for (long seq : new long[]{0L, 1L, 42L, -1L, Long.MAX_VALUE, Long.MIN_VALUE}) {
            assertEquals(seq, ControlCodec.decodeAck(ControlCodec.encodeAck(seq)),
                    "seq=" + seq + " 经 zigzag64 往返须无损");
        }
    }

    @Test
    void ackFrameLayoutShouldMatchProtocolHeader() {
        byte[] frame = ControlCodec.encodeAck(42L);
        assertEquals(ControlCodec.MAGIC, frame[0] & 0xFF, "魔数 'A'");
        assertEquals(ControlCodec.VERSION, frame[1] & 0xFF);
        assertEquals(MsgType.ACK.code(), frame[2] & 0xFF);
        assertEquals(ControlCodec.FLAG_HAS_SEQ, frame[3], "flags bit0 标记携带 seq");
        assertTrue(frame.length >= 5 && frame.length <= ControlCodec.MAX_CONTROL_FRAME,
                "帧长精确裁剪且不超上限");
    }

    @Test
    void pingPongShouldBeBareFramesWithoutSeq() {
        byte[] ping = ControlCodec.encodePing();
        byte[] pong = ControlCodec.encodePong();
        assertEquals(4, ping.length, "PING/PONG 不携带 seq，恒 4 字节");
        assertEquals(4, pong.length);
        assertEquals(MsgType.PING, ControlCodec.decode(ping).type());
        assertEquals(MsgType.PONG, ControlCodec.decode(pong).type());
        assertEquals(0L, ControlCodec.decode(ping).seq());
    }

    @Test
    void decodeAckShouldRejectNonAckType() {
        assertThrows(CorruptFrameException.class, () -> ControlCodec.decodeAck(ControlCodec.encodePing()),
                "decodeAck 严格校验类型为 ACK");
    }

    @Test
    void decodeShouldRejectProtocolViolations() {
        byte[] ack = ControlCodec.encodeAck(7L);
        // 魔数错
        byte[] badMagic = ack.clone();
        badMagic[0] = 0x00;
        assertThrows(CorruptFrameException.class, () -> ControlCodec.decode(badMagic));
        // 版本错
        byte[] badVersion = ack.clone();
        badVersion[1] = 0x02;
        assertThrows(CorruptFrameException.class, () -> ControlCodec.decode(badVersion));
        // 未知类型
        byte[] badType = ack.clone();
        badType[2] = 0x7F;
        assertThrows(CorruptFrameException.class, () -> ControlCodec.decode(badType));
        // 尾部多余字节
        byte[] trailing = new byte[ack.length + 1];
        System.arraycopy(ack, 0, trailing, 0, ack.length);
        assertThrows(CorruptFrameException.class, () -> ControlCodec.decode(trailing),
                "expectEnd 拒绝帧尾残留");
    }
}
