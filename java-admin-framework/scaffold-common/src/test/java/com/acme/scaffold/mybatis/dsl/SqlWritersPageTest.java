package com.acme.scaffold.mybatis.dsl;

import com.acme.scaffold.common.api.dto.PageQuery;
import com.acme.scaffold.common.api.dto.PageResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlWritersPageTest {

    private static final class CountingMapper implements DynamicMapper {
        private final long count;
        private int selectCalls;

        CountingMapper(long count) {
            this.count = count;
        }

        @Override
        public List<Map<String, Object>> select(DynamicStatement statement) {
            selectCalls++;
            return List.of();
        }

        @Override
        public Map<String, Object> selectOne(DynamicStatement statement) {
            return Map.of("__mb0", count);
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
    }

    @Test
    void fetchCountShouldSaturateInsteadOfOverflowing() {
        CountingMapper mapper = new CountingMapper(3_000_000_000L);
        DSLContext ctx = new DSLContext(mapper, List.of());
        assertEquals(Integer.MAX_VALUE, ctx.fetchCount(DSL.table("t_demo")));
    }

    @Test
    void countShouldReturnLongWithoutIntTruncation() {
        CountingMapper mapper = new CountingMapper(3_000_000_000L);
        DSLContext ctx = new DSLContext(mapper, List.of());
        assertEquals(3_000_000_000L, SqlWriters.count(ctx, SqlTables.SYS_USER, DSL.trueCondition()));
    }

    @Test
    void pageShouldSkipSelectWhenOffsetBeyondTotal() {
        CountingMapper mapper = new CountingMapper(2L);
        DSLContext ctx = new DSLContext(mapper, List.of());
        PageResult<Record> empty = SqlWriters.page(ctx, SqlTables.SYS_USER,
                Record.class, DSL.trueCondition(), PageQuery.of(3, 10));
        assertEquals(2L, empty.total());
        assertTrue(empty.records().isEmpty());
        assertEquals(0, mapper.selectCalls);

        PageResult<Record> first = SqlWriters.page(ctx, SqlTables.SYS_USER,
                Record.class, DSL.trueCondition(), PageQuery.of(1, 10));
        assertEquals(2L, first.total());
        assertEquals(1, mapper.selectCalls);
    }
}
