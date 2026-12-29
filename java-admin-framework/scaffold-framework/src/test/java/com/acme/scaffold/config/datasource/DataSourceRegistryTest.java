package com.acme.scaffold.config.datasource;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 数据源注册表关闭回调与构造失败清理回归。 */
class DataSourceRegistryTest {

    // 匿名子类字段在超类构造器执行时尚未初始化，故用静态列表捕获构造期创建的连接池
    private static final List<HikariDataSource> CREATED = new ArrayList<>();

    private MultiDataSourceProperties properties(String secondUrl) {
        MultiDataSourceProperties props = new MultiDataSourceProperties();
        props.setPrimary("primary");
        MultiDataSourceProperties.DataSourceProperties first = new MultiDataSourceProperties.DataSourceProperties();
        first.setUrl("jdbc:mysql://localhost:3306/primary");
        MultiDataSourceProperties.DataSourceProperties second = new MultiDataSourceProperties.DataSourceProperties();
        second.setUrl(secondUrl);
        LinkedHashMap<String, MultiDataSourceProperties.DataSourceProperties> entries = new LinkedHashMap<>();
        entries.put("primary", first);
        entries.put("report", second);
        props.setEntries(entries);
        return props;
    }

    @Test
    void destroyIsAnnotatedWithPreDestroyAndIdempotent() throws Exception {
        Method destroy = DataSourceRegistry.class.getMethod("destroy");
        assertTrue(destroy.isAnnotationPresent(PreDestroy.class), "destroy 应由 Spring 容器在关闭时回调");

        DataSourceRegistry registry = new DataSourceRegistry(properties("jdbc:mysql://localhost:3306/report"));
        registry.destroy();
        registry.destroy();
        assertTrue(((HikariDataSource) registry.primary()).isClosed());
    }

    @Test
    void failedConstructionClosesAlreadyBuiltPools() {
        CREATED.clear();
        IllegalStateException error = assertThrows(IllegalStateException.class, () ->
                new DataSourceRegistry(properties("jdbc:mysql://localhost:3306/report")) {
                    @Override
                    HikariDataSource build(String name, MultiDataSourceProperties.DataSourceProperties p) {
                        HikariDataSource ds = super.build(name, p);
                        CREATED.add(ds);
                        if ("report".equals(name)) {
                            throw new IllegalStateException("simulated failure");
                        }
                        return ds;
                    }
                });
        assertEquals("simulated failure", error.getMessage());
        assertEquals(2, CREATED.size());
        assertTrue(CREATED.stream().allMatch(HikariDataSource::isClosed),
                "构造失败时必须关闭此前已创建的连接池");
    }
}
