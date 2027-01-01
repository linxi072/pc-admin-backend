package com.acme.scaffold.security.permission;

import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.Record1;
import com.acme.scaffold.mybatis.dsl.Select;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;

/**
 * 把 {@link DataScopeContext} 里的范围结果翻译成 jOOQ 查询条件，供 Service 直接拼进 WHERE。
 *
 * <p>规则（fail-closed，配置缺失/异常一律不放行任何数据行）：
 * <ul>
 *   <li>无上下文 / {@code ALL} → 无上下文返回恒假，仅显式 {@code ALL} 不加条件；</li>
 *   <li>{@code SELF} → 有「本人」列时按 {@code userColumn = 当前用户}；没有时退化为
 *       「本人所属部门」子查询（如部门树），用户未挂部门则查不到任何行；</li>
 *   <li>{@code DEPT / DEPT_AND_CHILD / CUSTOM} → {@code orgColumn IN (机构集合)}；</li>
 *   <li>机构集合为空或目标列缺失 → 恒假并记录 WARN。</li>
 * </ul>
 */
@Slf4j
public final class DataScopeConditions {

    private static final SqlTables.TableRef USER_ORG = SqlTables.SYS_USER_ORG;
    private static final SqlTables.TableRef USER = SqlTables.SYS_USER;

    private DataScopeConditions() {
    }

    /** 机构维度过滤；该资源没有「本人」语义（如部门树）时用此重载。 */
    public static Condition of(SqlTables.TableRef table, String orgColumn) {
        return of(table, orgColumn, null);
    }

    /**
     * 机构 + 本人维度过滤。
     *
     * @param orgColumn  机构列名，如 sys_user.org_id
     * @param userColumn 「本人」列名，如 sys_user.id；该资源没有本人语义时传 null
     */
    public static Condition of(SqlTables.TableRef table, String orgColumn, String userColumn) {
        DataScopeContext.Scope scope = DataScopeContext.current();
        if (scope == null || scope.result() == null) {
            log.warn("数据权限上下文缺失，按 fail-closed 拒绝查询: table={}", table.name());
            return DSL.falseCondition();
        }
        DataScopeResult result = scope.result();
        if (result.unrestricted()) {
            return DSL.trueCondition();
        }
        if (result.selfOnly()) {
            if (scope.userId() == null) {
                log.warn("数据权限为 SELF 但无登录用户，按 fail-closed 拒绝查询: table={}", table.name());
                return DSL.falseCondition();
            }
            if (userColumn != null && table.has(userColumn)) {
                return table.field(userColumn, Long.class).eq(scope.userId());
            }
            if (orgColumn != null && table.has(orgColumn)) {
                // 没有「本人」列的资源（如部门树）：退化为「本人所属部门」
                return table.field(orgColumn, Long.class).in(orgOfUser(scope.userId()));
            }
            log.warn("数据权限为 SELF 但目标列缺失，按 fail-closed 拒绝查询: table={}", table.name());
            return DSL.falseCondition();
        }
        if (orgColumn == null || !table.has(orgColumn)) {
            // sys_user 已无 org_id 单列，机构过滤改走 sys_user_org 关联表
            if (table.name().equals(USER.name()) && "org_id".equals(orgColumn)) {
                Set<Long> orgIds = result.orgIds();
                if (orgIds == null || orgIds.isEmpty()) {
                    return DSL.falseCondition();
                }
                return USER.field("id", Long.class).in(userIdsInOrgs(orgIds));
            }
            log.warn("数据权限列缺失，按 fail-closed 拒绝查询: table={}, orgColumn={}", table.name(), orgColumn);
            return DSL.falseCondition();
        }
        Set<Long> orgIds = result.orgIds();
        if (orgIds == null || orgIds.isEmpty()) {
            log.warn("数据权限机构集合为空，按 fail-closed 拒绝查询: table={}", table.name());
            return DSL.falseCondition();
        }
        return table.field(orgColumn, Long.class).in(orgIds);
    }

    /** 取本人所属部门的子查询；用户未挂部门时结果为空，对应「查不到任何行」。 */
    private static Select<Record1<Long>> orgOfUser(Long userId) {
        return DSL.select(USER_ORG.field("org_id", Long.class))
                .from(USER_ORG.table())
                .where(SqlWriters.withTenant(USER_ORG, DSL.and(
                        USER_ORG.field("user_id", Long.class).eq(userId),
                        USER_ORG.field("is_primary", Integer.class).eq(1))));
    }

    /** 取归属指定机构集合的用户ID子查询（基于 sys_user_org 多对多关联表）。 */
    private static Select<Record1<Long>> userIdsInOrgs(Set<Long> orgIds) {
        return DSL.select(USER_ORG.field("user_id", Long.class))
                .from(USER_ORG.table())
                .where(SqlWriters.withTenant(USER_ORG,
                        USER_ORG.field("org_id", Long.class).in(orgIds)));
    }
}
