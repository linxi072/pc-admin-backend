package com.acme.scaffold.mybatis.dsl;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlStatementListenerTest {

    @Test
    void fetchCountAndFetchExistsShouldFireExecuteListeners() {
        List<String> events = new ArrayList<>();
        ExecuteListener listener = new ExecuteListener() {
            @Override
            public void executeStart(ExecuteContext ctx) {
                events.add("start:" + ctx.sql());
            }

            @Override
            public void executeEnd(ExecuteContext ctx) {
                events.add("end:" + ctx.sql());
            }
        };
        DynamicMapper mapper = new DynamicMapper() {
            @Override
            public List<Map<String, Object>> select(DynamicStatement statement) {
                return List.of();
            }

            @Override
            public Map<String, Object> selectOne(DynamicStatement statement) {
                return Map.of("__mb0", 3);
            }

            @Override
            public int update(DynamicStatement statement) {
                return 0;
            }

            @Override
            public int insert(DynamicStatement statement) {
                return 0;
            }

            @Override
            public int delete(DynamicStatement statement) {
                return 0;
            }
        };
        DSLContext ctx = new DSLContext(mapper, List.of(listener));

        int count = ctx.select(DSL.field("id", Long.class))
                .from(DSL.table("t_demo"))
                .fetchCount();
        assertEquals(3, count);
        assertEquals(2, events.size());
        assertTrue(events.get(0).startsWith("start:SELECT count(*)"));
        assertTrue(events.get(1).startsWith("end:SELECT count(*)"));

        events.clear();
        boolean exists = ctx.select(DSL.field("id", Long.class))
                .from(DSL.table("t_demo"))
                .fetchExists();
        assertTrue(exists);
        assertEquals(2, events.size());
        assertTrue(events.get(0).startsWith("start:SELECT 1 AS"));
        assertTrue(events.get(1).startsWith("end:SELECT 1 AS"));
    }

    @Test
    void failingExecuteStartShouldNotPoisonSubsequentExecution() {
        boolean[] fail = {true};
        List<String> ended = new ArrayList<>();
        DSLContext ctx = new DSLContext(new DynamicMapper() {
            @Override
            public List<Map<String, Object>> select(DynamicStatement statement) {
                return List.of(Map.of("id", 1L));
            }

            @Override
            public Map<String, Object> selectOne(DynamicStatement statement) {
                return null;
            }

            @Override
            public int update(DynamicStatement statement) {
                return 0;
            }

            @Override
            public int insert(DynamicStatement statement) {
                return 0;
            }

            @Override
            public int delete(DynamicStatement statement) {
                return 0;
            }
        }, List.of(new ExecuteListener() {
            @Override
            public void executeStart(ExecuteContext context) {
                if (fail[0]) {
                    throw new IllegalStateException("listener failed");
                }
            }

            @Override
            public void executeEnd(ExecuteContext context) {
                ended.add(context.sql());
            }
        }));

        try {
            ctx.select(DSL.field("id", Long.class)).from(DSL.table("t_demo")).fetch();
            throw new AssertionError("预期监听钩子异常向外抛出");
        } catch (IllegalStateException expected) {
            assertEquals("listener failed", expected.getMessage());
        }
        assertTrue(ended.isEmpty());

        fail[0] = false;
        assertEquals(1, ctx.select(DSL.field("id", Long.class)).from(DSL.table("t_demo")).fetch().size());
        assertEquals(1, ended.size());
    }
}
