package com.acme.scaffold.codegen.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.codegen.domain.TableMetaView;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.Record;
import com.acme.scaffold.mybatis.dsl.RecordMapper;
import com.acme.scaffold.mybatis.dsl.SqlStatement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * 表结构读取服务回归：information_schema 原生查询按 SQL 特征路由桩——
 * 空白表名不触库直接返回 null（上层转 404）、表不存在（注释查询空）返回 null、
 * 字段元信息映射（tinyint(1) → Boolean、主键/可空/自增标志、驼峰字段名、
 * 表名推导类名）、业务表清单。行数据用真实 Record（Map 构造），持久层经 mock(DSLContext)。
 */
class TableSchemaServiceTest {

    private DSLContext dsl;
    private TableSchemaService service;

    @BeforeEach
    void setUp() {
        dsl = mock(DSLContext.class);
        service = new TableSchemaService(dsl);
    }

    private static Record row(Map<String, Object> values) {
        return new Record(values, List.copyOf(values.keySet()));
    }

    private void stubQueryBySql() {
        // resultQuery 的 varargs binds 数量不定（注释查询带 1 参、清单查询 0 参），用 any(Object[].class) 通配
        when(dsl.resultQuery(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            @SuppressWarnings("unchecked")
            SqlStatement<Record> stmt = mock(SqlStatement.class);
            if (sql.contains("TABLE_COMMENT")) {
                Mockito.doAnswer(a -> {
                    RecordMapper<Record, String> mapper = a.getArgument(0);
                    return mapper.map(row(Map.of("TABLE_COMMENT", "用户表")));
                }).when(stmt).fetchOne(any(RecordMapper.class));
            } else if (sql.contains("information_schema.COLUMNS")) {
                // 字段元信息经 forEach(Consumer) 逐行消费
                Mockito.doAnswer(a -> {
                    java.util.function.Consumer<Record> consumer = a.getArgument(0);
                    consumer.accept(row(Map.of("COLUMN_NAME", "id", "DATA_TYPE", "bigint",
                            "COLUMN_TYPE", "bigint", "COLUMN_COMMENT", "主键",
                            "COLUMN_KEY", "PRI", "IS_NULLABLE", "NO", "EXTRA", "auto_increment")));
                    consumer.accept(row(Map.of("COLUMN_NAME", "user_name", "DATA_TYPE", "varchar",
                            "COLUMN_TYPE", "varchar(64)", "COLUMN_COMMENT", "用户名",
                            "COLUMN_KEY", "", "IS_NULLABLE", "YES", "EXTRA", "")));
                    consumer.accept(row(Map.of("COLUMN_NAME", "deleted", "DATA_TYPE", "tinyint",
                            "COLUMN_TYPE", "tinyint(1)", "COLUMN_COMMENT", "删除标记",
                            "COLUMN_KEY", "", "IS_NULLABLE", "NO", "EXTRA", "")));
                    return null;
                }).when(stmt).forEach(any());
            } else if (sql.contains("TABLE_NAME FROM")) {
                Mockito.doAnswer(a -> {
                    RecordMapper<Record, String> mapper = a.getArgument(0);
                    return List.of(mapper.map(row(Map.of("TABLE_NAME", "sys_user"))),
                            mapper.map(row(Map.of("TABLE_NAME", "sys_role"))));
                }).when(stmt).fetch(any(RecordMapper.class));
            }
            return stmt;
        });
    }

    @Test
    void tableMetaShouldReturnNullForBlankNameWithoutQuery() {
        assertNull(service.tableMeta(null));
        assertNull(service.tableMeta("   "));
        verify(dsl, Mockito.never()).resultQuery(anyString(), any(Object[].class));
    }

    @Test
    void tableMetaShouldReturnNullWhenTableMissing() {
        when(dsl.resultQuery(anyString(), any(Object[].class))).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            SqlStatement<Record> stmt = mock(SqlStatement.class);
            Mockito.doAnswer(a -> null).when(stmt).fetchOne(any(RecordMapper.class));
            return stmt;
        });
        assertNull(service.tableMeta("no_such_table"));
    }

    @Test
    void tableMetaShouldMapColumnsWithJavaTypesAndFlags() {
        stubQueryBySql();

        TableMetaView meta = service.tableMeta("sys_user");

        assertEquals("sys_user", meta.tableName());
        assertEquals("User", meta.className());
        assertEquals("用户表", meta.comment());
        assertEquals(3, meta.columns().size());

        // 主键：bigint → Long、自增
        var id = meta.columns().get(0);
        assertEquals("id", id.columnName());
        assertEquals("Long", id.javaType());
        assertTrue(id.primaryKey());
        assertTrue(id.autoIncrement());
        assertFalse(id.nullable());

        // 驼峰字段名映射
        var userName = meta.columns().get(1);
        assertEquals("String", userName.javaType());
        assertEquals("userName", userName.javaField());
        assertTrue(userName.nullable());

        // tinyint(1) → Boolean（布尔语义列）
        var deleted = meta.columns().get(2);
        assertEquals("Boolean", deleted.javaType());
        assertFalse(deleted.autoIncrement());
    }

    @Test
    void listTablesShouldReturnBusinessTables() {
        stubQueryBySql();

        List<String> tables = service.listTables();

        assertEquals(List.of("sys_user", "sys_role"), tables);
    }
}
