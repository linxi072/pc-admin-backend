package com.acme.scaffold.mybatis.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * 去重计数下推回归：COUNT(DISTINCT ...) 渲染为 SQL 侧聚合——禁止以
 * {@code selectDistinct(...).fetch().size()} 的形态把全量去重结果拉进堆内计数
 * （活跃会话/登录日志等大表场景内存无界）。
 */
class CountDistinctRenderTest {

    @Test
    void countDistinctShouldRenderSqlSideAggregation() {
        Field<Integer> sessions = DSL.countDistinct(
                new Field<>("session_id", String.class));
        assertEquals("count(distinct session_id)", sessions.sql());

        Field<Integer> users = DSL.countDistinct(new Field<>("user_id", Long.class));
        assertEquals("count(distinct user_id)", users.sql());
        assertEquals(0, users.binds().size(), "去重计数不应引入绑定参数");
    }
}
