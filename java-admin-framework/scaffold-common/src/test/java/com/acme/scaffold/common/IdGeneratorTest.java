package com.acme.scaffold.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 轻量雪花 ID 生成器回归：workerId 边界、ID 结构位段与批量唯一性。 */
class IdGeneratorTest {

    @AfterEach
    void resetWorkerId() {
        IdGenerator.setWorkerId(1L);
    }

    @Test
    void workerIdShouldBeBoundedTo10Bits() {
        IdGenerator.setWorkerId(0L);
        IdGenerator.setWorkerId(1023L);
        IllegalArgumentException under = assertThrows(IllegalArgumentException.class,
                () -> IdGenerator.setWorkerId(-1L));
        IllegalArgumentException over = assertThrows(IllegalArgumentException.class,
                () -> IdGenerator.setWorkerId(1024L));
        assertTrue(under.getMessage().contains("workerId 超出范围"));
        assertTrue(over.getMessage().contains("[0, 1023]"), "10 位 workerId 上界 1023");
    }

    @Test
    void nextIdShouldEncodeWorkerIdAndTimestamp() {
        IdGenerator.setWorkerId(7L);
        long id = IdGenerator.nextId();
        assertEquals(7L, (id >> 12) & 1023, "workerId 占 12-21 位");
        long ts = (id >> 22) + 1700000000000L;
        long skew = Math.abs(ts - System.currentTimeMillis());
        assertTrue(skew < 5000, "时间戳位段应接近当前时间，偏移 " + skew + "ms");
        assertEquals(0, id >> 63, "ID 恒为非负（符号位为 0）");
    }

    @Test
    void batchGenerationShouldBeUniqueAndMonotonic() {
        IdGenerator.setWorkerId(2L);
        long prev = -1L;
        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            long id = IdGenerator.nextId();
            assertTrue(id > prev, "同 worker 下 ID 严格递增（时间戳/序列单调）");
            assertTrue(seen.add(id), "批量生成不得重复");
            prev = id;
        }
    }
}
