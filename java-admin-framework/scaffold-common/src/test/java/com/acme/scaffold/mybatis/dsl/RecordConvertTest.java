package com.acme.scaffold.mybatis.dsl;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RecordConvertTest {

    @Test
    void longSnowflakeIdToBigDecimalShouldKeepPrecision() {
        long id = 1987654321098765432L;
        BigDecimal converted = Record.convert(id, BigDecimal.class);
        assertEquals(BigDecimal.valueOf(id), converted);
        assertEquals("1987654321098765432", converted.toPlainString());
    }

    @Test
    void highPrecisionDecimalAndBigIntegerShouldConvertExactly() {
        BigDecimal amount = new BigDecimal("12345678901234567890.0123456789");
        assertEquals(amount, Record.convert(amount, BigDecimal.class));
        assertEquals(new BigInteger("12345678901234567890"), Record.convert(amount, BigInteger.class));

        BigInteger big = new BigInteger("19876543210987654321");
        assertEquals(new BigDecimal(big), Record.convert(big, BigDecimal.class));
        assertEquals(big, Record.convert(big, BigInteger.class));
        assertEquals(new BigDecimal("1987654321098765432"), Record.convert(1987654321098765432L, BigDecimal.class));
    }

    @Test
    void floatingSourceShouldStillConvertToBigDecimal() {
        assertEquals(BigDecimal.valueOf(1.25d), Record.convert(1.25d, BigDecimal.class));
    }
}
