package com.acme.scaffold.kafka.consumer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import com.acme.scaffold.kafka.consumer.domain.model.PoisonMessage;
import com.acme.scaffold.kafka.consumer.domain.model.SysKafkaPoison;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.dao.DataAccessResourceFailureException;

/**
 * 毒消息（死信）落库存储回归：save/remove/findAll/size 与 SqlWriters 的交互契约，
 * 以及「存储降级不向消费主循环上抛」的容错约定（save 失败返回 false、查询失败返回空快照）。
 */
class DslPoisonMessageStoreTest {

    private static final long NOW = 1764576000000L;

    private static PoisonMessage poison(String id) {
        return new PoisonMessage(id, "t", 0, 42L, "k-1", "{}", 3,
                "java.lang.IllegalStateException: boom", NOW);
    }

    private static SysKafkaPoison row(String poisonId) {
        SysKafkaPoison row = new SysKafkaPoison();
        row.setId(1L);
        row.setPoisonId(poisonId);
        row.setTopic("t");
        row.setPartition(0);
        row.setOffset(42L);
        row.setMsgKey("k-1");
        row.setPayloadPreview("{}");
        row.setAttempts(3);
        row.setLastError("java.lang.IllegalStateException: boom");
        row.setDetectedAt(NOW);
        return row;
    }

    @Test
    void saveShouldInsertRowAndReturnTrue() {
        DslPoisonMessageStore store = new DslPoisonMessageStore(mock(DSLContext.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            assertTrue(store.save(poison("p-1")));

            ArgumentCaptor<SysKafkaPoison> captor = ArgumentCaptor.forClass(SysKafkaPoison.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.SYS_KAFKA_POISON), captor.capture()));
            SysKafkaPoison row = captor.getValue();
            assertEquals("p-1", row.getPoisonId());
            assertEquals("t", row.getTopic());
            assertEquals(0, row.getPartition());
            assertEquals(42L, row.getOffset());
            assertEquals("k-1", row.getMsgKey());
            assertEquals("{}", row.getPayloadPreview());
            assertEquals(3, row.getAttempts());
            assertEquals(NOW, row.getDetectedAt());
        }
    }

    @Test
    void saveFailureShouldReturnFalseInsteadOfThrowing() {
        DslPoisonMessageStore store = new DslPoisonMessageStore(mock(DSLContext.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.insert(any(DSLContext.class),
                            eq(SqlTables.SYS_KAFKA_POISON), any(SysKafkaPoison.class)))
                    .thenThrow(new DataAccessResourceFailureException("db down"));

            assertFalse(store.save(poison("p-1")), "存储降级必须返回 false，由消费侧计数兜底");
        }
    }

    @Test
    void removeExistingShouldDeleteAndReturnMessage() {
        DslPoisonMessageStore store = new DslPoisonMessageStore(mock(DSLContext.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.SYS_KAFKA_POISON),
                            eq(SysKafkaPoison.class), any())).thenReturn(row("p-1"));

            PoisonMessage removed = store.remove("p-1");

            assertEquals("p-1", removed.id());
            assertEquals(42L, removed.offset());
            assertEquals(3, removed.attempts());
            assertEquals(NOW, removed.detectedAtEpochMillis());
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.SYS_KAFKA_POISON), eq("poison_id"), eq("p-1")));
        }
    }

    @Test
    void removeMissingShouldReturnNullWithoutDelete() {
        DslPoisonMessageStore store = new DslPoisonMessageStore(mock(DSLContext.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.SYS_KAFKA_POISON),
                            eq(SysKafkaPoison.class), any())).thenReturn(null);

            assertNull(store.remove("nope"));
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class), any(),
                    any(), any()), org.mockito.Mockito.times(0));
        }
    }

    @Test
    void findAllShouldMapRows() {
        DslPoisonMessageStore store = new DslPoisonMessageStore(mock(DSLContext.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_KAFKA_POISON),
                            eq(SysKafkaPoison.class), any(), any()))
                    .thenReturn(List.of(row("p-1"), row("p-2")));

            List<PoisonMessage> all = store.findAll();

            assertEquals(2, all.size());
            assertEquals("p-1", all.get(0).id());
            assertEquals("p-2", all.get(1).id());
        }
    }

    @Test
    void findAllFailureShouldReturnEmptySnapshot() {
        DslPoisonMessageStore store = new DslPoisonMessageStore(mock(DSLContext.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_KAFKA_POISON),
                            eq(SysKafkaPoison.class), any(), any()))
                    .thenThrow(new DataAccessResourceFailureException("db down"));

            assertEquals(List.of(), store.findAll(), "查询失败返回空快照，不上抛");
        }
    }

    @Test
    void sizeShouldCountAndFallBackToZeroOnFailure() {
        DslPoisonMessageStore store = new DslPoisonMessageStore(mock(DSLContext.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.SYS_KAFKA_POISON),
                    any())).thenReturn(42L);
            assertEquals(42, store.size());

            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.SYS_KAFKA_POISON),
                    any())).thenThrow(new DataAccessResourceFailureException("db down"));
            assertEquals(0, store.size(), "计数失败按 0 处理，写入侧由 save 失败兜底");
        }
    }
}
