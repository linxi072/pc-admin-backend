package com.acme.scaffold.security.permission;

import com.acme.scaffold.common.tenant.TenantContext;
import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.common.tenant.TenantProperties;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.DynamicMapper;
import com.acme.scaffold.mybatis.dsl.DynamicStatement;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 数据权限关联子查询的租户作用域回归。 */
class DataScopeConditionsTenantTest {

    private static final class CapturingMapper implements DynamicMapper {
        String sql;
        List<Object> binds;

        @Override
        public List<Map<String, Object>> select(DynamicStatement statement) {
            sql = statement.getSql();
            binds = statement.getBinds();
            return List.of();
        }

        @Override
        public Map<String, Object> selectOne(DynamicStatement statement) {
            return Map.of();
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

    @BeforeEach
    void setUp() {
        TenantProperties props = new TenantProperties();
        props.setEnforce(true);
        TenantEnforcement.configure(props);
        TenantContext.set(7L, false);
    }

    @AfterEach
    void tearDown() {
        DataScopeContext.clear();
        TenantContext.clear();
        TenantEnforcement.configure(new TenantProperties());
    }

    @Test
    void selfScopeOrgSubqueryCarriesTenantScope() {
        DataScopeContext.set(new DataScopeContext.Scope(5L, DataScopeResult.self()));
        CapturingMapper mapper = new CapturingMapper();
        new DSLContext(mapper).selectFrom(SqlTables.SYS_ORG.table())
                .where(SqlWriters.withTenant(SqlTables.SYS_ORG,
                        DataScopeConditions.of(SqlTables.SYS_ORG, "id")))
                .fetch();

        assertTenantScopedTwice(mapper);
    }

    @Test
    void customScopeUserSubqueryCarriesTenantScope() {
        DataScopeContext.set(new DataScopeContext.Scope(5L, DataScopeResult.ofOrgs(Set.of(100L))));
        CapturingMapper mapper = new CapturingMapper();
        new DSLContext(mapper).selectFrom(SqlTables.SYS_USER.table())
                .where(SqlWriters.withTenant(SqlTables.SYS_USER,
                        DataScopeConditions.of(SqlTables.SYS_USER, "org_id")))
                .fetch();

        assertTenantScopedTwice(mapper);
    }

    private static void assertTenantScopedTwice(CapturingMapper mapper) {
        String sql = mapper.sql == null ? "" : mapper.sql;
        int occurrences = 0;
        int idx = 0;
        // 动态 SQL 渲染后绑定占位为 #{binds[n]}（jOOQ 时代为 ?）
        String marker = "tenant_id = #{binds[";
        while ((idx = sql.indexOf(marker, idx)) >= 0) {
            occurrences++;
            idx += marker.length();
        }
        assertTrue(occurrences >= 2, "主查询与 sys_user_org 子查询均应带 tenant_id: " + sql);
        long tenantBinds = mapper.binds.stream().filter(v -> Long.valueOf(7L).equals(v)).count();
        assertTrue(tenantBinds >= 2, "租户绑定值应同时出现在主查询与子查询: " + mapper.binds);
    }
}
