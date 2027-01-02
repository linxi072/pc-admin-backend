package com.acme.scaffold.common.messaging.codec;

import com.acme.scaffold.common.messaging.domain.MsgType;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** 非法 Envelope 字段须归一为 CorruptFrameException，避免穿透网关协议拒绝分支。 */
class FrameCodecTest {

    @Test
    void invalidEnvelopeFieldsThrowCorruptFrameException() {
        assertThrows(CorruptFrameException.class, () -> FrameCodec.decode((byte[]) null));
        assertThrows(CorruptFrameException.class, () -> FrameCodec.decode(rawFrame("m1", "k1", 0)));
        assertThrows(CorruptFrameException.class, () -> FrameCodec.decode(rawFrame("", "k1", 123L)));
        assertThrows(CorruptFrameException.class, () -> FrameCodec.decode(rawFrame("m1", " ", 123L)));
    }

    private static byte[] rawFrame(String msgId, String key, long timestamp) {
        byte[] id = msgId.getBytes(StandardCharsets.UTF_8);
        byte[] k = key.getBytes(StandardCharsets.UTF_8);
        int size = 4 + Varint.varintSize(0) + Varint.zigZag64Size(0)
                + Varint.varintSize(id.length) + id.length
                + Varint.varintSize(k.length) + k.length
                + Varint.zigZag64Size(timestamp);
        byte[] out = new byte[size];
        int pos = 0;
        out[pos++] = (byte) FrameCodec.MAGIC;
        out[pos++] = (byte) FrameCodec.VERSION;
        out[pos++] = (byte) MsgType.DATA.code();
        out[pos++] = 0;
        pos = Varint.writeVarint(out, pos, 0);
        pos = Varint.writeZigZag64(out, pos, 0);
        pos = Varint.writeVarint(out, pos, id.length);
        System.arraycopy(id, 0, out, pos, id.length);
        pos += id.length;
        pos = Varint.writeVarint(out, pos, k.length);
        System.arraycopy(k, 0, out, pos, k.length);
        pos += k.length;
        Varint.writeZigZag64(out, pos, timestamp);
        return out;
    }
}
