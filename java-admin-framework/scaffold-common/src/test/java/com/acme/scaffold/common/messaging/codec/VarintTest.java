package com.acme.scaffold.common.messaging.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Varint/ZigZag 原语回归：全值域往返、64 位边界、协议防御（截断/越界/上限）。 */
class VarintTest {

    // ---------------------------------------------------------------- ZigZag 映射

    @Test
    void zigZag64ShouldRoundTripBoundaryValues() {
        long[] values = {0L, -1L, 1L, -2L, 2L, Long.MAX_VALUE, Long.MIN_VALUE,
                -4611686018427387904L, 4611686018427387903L};
        for (long value : values) {
            assertEquals(value, Varint.decodeZigZag64(Varint.encodeZigZag64(value)), "value=" + value);
        }
        assertEquals(0L, Varint.encodeZigZag64(0L));
        assertEquals(1L, Varint.encodeZigZag64(-1L), "小负数映射为 1（单字节可承载）");
        assertEquals(2L, Varint.encodeZigZag64(1L));
        assertEquals(-1L, Varint.encodeZigZag64(Long.MIN_VALUE), "无符号位模式形态");
        assertEquals(-2L, Varint.encodeZigZag64(Long.MAX_VALUE));
    }

    @Test
    void zigZag32ShouldRoundTripBoundaryValues() {
        int[] values = {0, -1, 1, Integer.MAX_VALUE, Integer.MIN_VALUE};
        for (int value : values) {
            assertEquals(value, Varint.decodeZigZag32(Varint.encodeZigZag32(value)), "value=" + value);
        }
        assertEquals(1, Varint.encodeZigZag32(-1));
        assertEquals(2, Varint.encodeZigZag32(1));
    }

    // ---------------------------------------------------------------- 编码长度

    @Test
    void varintSizeShouldMatchWrittenLength() {
        long[] values = {0L, 1L, 127L, 128L, 300L, 16383L, 16384L,
                Integer.MAX_VALUE & 0xFFFFFFFFL, Long.MAX_VALUE, -1L};
        byte[] buf = new byte[Varint.MAX_VARINT_BYTES];
        for (long value : values) {
            int written = Varint.writeVarint(buf, 0, value);
            assertEquals(Varint.varintSize(value), written, "size 应等于实际写入长度: value=" + value);
            assertTrue(written <= Varint.MAX_VARINT_BYTES);
        }
        assertEquals(1, Varint.varintSize(127L));
        assertEquals(2, Varint.varintSize(128L));
        assertEquals(9, Varint.varintSize(Long.MAX_VALUE));
        assertEquals(10, Varint.varintSize(-1L), "负值按无符号 64 位计，最长 10 字节");
        assertEquals(10, Varint.varintSize(Long.MIN_VALUE));
        assertEquals(10, Varint.zigZag64Size(Long.MIN_VALUE));
        assertEquals(1, Varint.zigZag64Size(0L));
        assertEquals(1, Varint.zigZag64Size(-1L), "zigzag 保证小负数 1 字节");
    }

    // ---------------------------------------------------------------- 写读往返

    @Test
    void writeThenReadShouldRoundTripUnsignedSemantics() {
        long[] values = {0L, 1L, 127L, 128L, 300L, Long.MAX_VALUE, -1L, Long.MIN_VALUE};
        byte[] buf = new byte[Varint.MAX_VARINT_BYTES];
        for (long value : values) {
            int end = Varint.writeVarint(buf, 0, value);
            Varint.Reader reader = new Varint.Reader(buf, 0, end);
            assertEquals(value, reader.readVarint(), "无符号位模式往返: value=" + value);
            reader.expectEnd();
        }
    }

    @Test
    void zigZag64WriteThenReadShouldRoundTripSignedValues() {
        long[] values = {0L, -1L, 1L, Long.MAX_VALUE, Long.MIN_VALUE, -123456789L};
        byte[] buf = new byte[Varint.MAX_VARINT_BYTES];
        for (long value : values) {
            int end = Varint.writeZigZag64(buf, 0, value);
            Varint.Reader reader = new Varint.Reader(buf, 0, end);
            assertEquals(value, reader.readZigZag64(), "value=" + value);
            reader.expectEnd();
        }
    }

    @Test
    void writeVarintShouldSupportOffsetSequentialEncoding() {
        byte[] buf = new byte[16];
        int pos = Varint.writeVarint(buf, 0, 300L);
        pos = Varint.writeVarint(buf, pos, 7L);
        Varint.Reader reader = new Varint.Reader(buf, 0, pos);
        assertEquals(300L, reader.readVarint());
        assertEquals(7L, reader.readVarint());
        reader.expectEnd();
    }

    @Test
    void writeVarintShouldRejectInsufficientBuffer() {
        byte[] buf = new byte[1];
        assertThrows(IllegalArgumentException.class, () -> Varint.writeVarint(buf, 0, 300L),
                "300 需要 2 字节，缓冲区不足必须抛出");
        assertThrows(IllegalArgumentException.class, () -> Varint.writeVarint(new byte[2], 1, 300L),
                "偏移挤占末字节空间同样拒绝");
        assertThrows(IllegalArgumentException.class, () -> Varint.writeVarint(new byte[0], 0, 0L),
                "0 也要占 1 字节");
    }

    // ---------------------------------------------------------------- Reader 构造防御

    @Test
    void readerShouldValidateWindow() {
        byte[] buf = new byte[4];
        assertThrows(NullPointerException.class, () -> new Varint.Reader(null),
                "单参构造先取 buf.length，null 直接 NPE");
        assertThrows(IllegalArgumentException.class, () -> new Varint.Reader(buf, -1, 4));
        assertThrows(IllegalArgumentException.class, () -> new Varint.Reader(buf, 0, -1));
        assertThrows(IllegalArgumentException.class, () -> new Varint.Reader(buf, 2, 3), "offset+length 越界");
        Varint.Reader reader = new Varint.Reader(buf, 1, 2);
        assertEquals(1, reader.position());
        assertEquals(2, reader.remaining());
        assertTrue(reader.hasRemaining());
        reader.readByte();
        reader.readByte();
        assertFalse(reader.hasRemaining());
        assertEquals(0, reader.remaining());
    }

    // ---------------------------------------------------------------- 读取防御

    @Test
    void readVarintShouldRejectTruncatedSequence() {
        // 延续位一直为 1 但窗口先耗尽
        assertThrows(CorruptFrameException.class,
                () -> new Varint.Reader(new byte[]{(byte) 0x80}).readVarint());
        assertThrows(CorruptFrameException.class,
                () -> new Varint.Reader(new byte[]{(byte) 0x80, (byte) 0x80}).readVarint());
        assertThrows(CorruptFrameException.class, () -> new Varint.Reader(new byte[]{}).readVarint());
    }

    @Test
    void readVarintShouldRejectTenthByteOverflow() {
        // 第 10 字节数据位 > 1（bit63 之外仍有数据）→ 超出 64 位
        byte[] overflow = new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80,
                (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x02};
        assertThrows(CorruptFrameException.class, () -> new Varint.Reader(overflow).readVarint());
        // 第 10 字节仍带延续位 → 超过 10 字节上限
        byte[] tooLong = new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80,
                (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x81};
        assertThrows(CorruptFrameException.class, () -> new Varint.Reader(tooLong).readVarint());
    }

    @Test
    void readByteShouldReturnUnsignedValue() {
        Varint.Reader reader = new Varint.Reader(new byte[]{(byte) 0xFF, 0x00});
        assertEquals(255, reader.readByte());
        assertEquals(0, reader.readByte());
        assertThrows(CorruptFrameException.class, reader::readByte, "耗尽后再读必须截断异常");
    }

    @Test
    void readBytesShouldCopyAndDefendBoundaries() {
        byte[] payload = {1, 2, 3, 4};
        Varint.Reader reader = new Varint.Reader(payload, 1, 3);
        assertArrayEquals(new byte[]{2, 3, 4}, reader.readBytes(3));
        assertThrows(CorruptFrameException.class, () -> reader.readBytes(1), "剩余 0 字节不足");
        Varint.Reader negative = new Varint.Reader(payload);
        assertThrows(CorruptFrameException.class, () -> negative.readBytes(-1), "长度字段为负");
        assertThrows(CorruptFrameException.class, () -> negative.readBytes(5), "超过缓冲区长度");
    }

    @Test
    void readStringShouldRoundTripUtf8AndEnforceMaxLength() {
        byte[] len = new byte[Varint.MAX_VARINT_BYTES];
        String text = "中文abc";
        int end = Varint.writeVarint(len, 0, text.getBytes(StandardCharsets.UTF_8).length);
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        byte[] frame = new byte[end + body.length];
        System.arraycopy(len, 0, frame, 0, end);
        System.arraycopy(body, 0, frame, end, body.length);
        Varint.Reader reader = new Varint.Reader(frame);
        assertEquals(text, reader.readString(64));
        reader.expectEnd();
    }

    @Test
    void readStringShouldRejectLengthOutOfRange() {
        // 长度前缀 10，实际载荷 2 字节且 maxLength=5 → 越界
        byte[] frame = {10, 'a', 'b'};
        assertThrows(CorruptFrameException.class, () -> new Varint.Reader(frame).readString(5));
        // 长度前缀解码为负 long（bit63 置位）→ 直接拒绝
        byte[] negativeLen = new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80,
                (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01};
        assertThrows(CorruptFrameException.class, () -> new Varint.Reader(negativeLen).readString(64));
    }

    @Test
    void expectEndShouldDetectTrailingBytes() {
        new Varint.Reader(new byte[0]).expectEnd();
        assertThrows(CorruptFrameException.class,
                () -> new Varint.Reader(new byte[]{0x01, 0x02}).expectEnd(), "帧尾残留必须拒绝");
    }
}
