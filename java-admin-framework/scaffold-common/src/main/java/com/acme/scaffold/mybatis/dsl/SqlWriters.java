package com.acme.scaffold.mybatis.dsl;

import com.acme.scaffold.common.IdGenerator;
import com.acme.scaffold.common.api.dto.PageQuery;
import com.acme.scaffold.common.api.dto.PageResult;
import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.Field;
import com.acme.scaffold.mybatis.dsl.OrderField;
import com.acme.scaffold.mybatis.dsl.Query;
import com.acme.scaffold.mybatis.dsl.Record;
import com.acme.scaffold.mybatis.dsl.SelectConditionStep;
import com.acme.scaffold.mybatis.dsl.SnakeRecordMapper;

import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.lang.reflect.Method;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * jOOQ 读写辅助层，替代 MyBatis-Plus 的 BaseMapper / Wrapper / 分页插件 / MetaObjectHandler。
 * <ul>
 *   <li>写入：POJO（camelCase）→ 列（snake_case），自动填充 id / tenant_id / deleted / version / 时间字段；</li>
 *   <li>读取：Record → POJO 由 {@link SnakeRecordMapper} 完成；</li>
 *   <li>逻辑删除：{@link #notDeleted} 谓词 + {@link #delete} 的 logical 开关；</li>
 *   <li>null 字段不写入（沿用 MyBatis-Plus 的 NOT_NULL 字段策略），交由数据库默认值处理。</li>
 * </ul>
 */
public final class SqlWriters {

    private SqlWriters() {
    }

    // ------------------------------------------------------------------
    // 写入
    // ------------------------------------------------------------------

    /** 插入实体，自动填充 id / tenant_id / deleted / version / created_at / updated_at。 */
    public static <T> void insert(DSLContext dsl, SqlTables.TableRef table, T pojo) {
        Map<String, Object> values = columnValues(pojo, table);
        // 复用与 batchInsert 一致的自动填充逻辑，保证单条/批量写入口径同源
        fillAutoColumns(pojo, table, values);
        if (values.isEmpty()) {
            return;
        }
        dsl.insertInto(table.table()).set(toFieldMap(table, values)).execute();
    }

    /**
     * 批量插入实体集合，复用与 {@link #insert} 一致的 id / tenant_id / deleted / version / 时间字段自动填充。
     * <p>逐行构造同构 INSERT 并通过 {@code dsl.batch(...)} 合并为单次批处理，消除逐条 insert 的多次往返开销；
     * 每行生成的 id 会回填到对应 POJO（与 {@link #insert} 行为一致）。
     */
    public static <T> void batchInsert(DSLContext dsl, SqlTables.TableRef table, List<T> pojos) {
        if (pojos == null || pojos.isEmpty()) {
            return;
        }
        List<Query> queries = new ArrayList<>(pojos.size());
        for (T pojo : pojos) {
            Map<String, Object> values = columnValues(pojo, table);
            fillAutoColumns(pojo, table, values);
            if (values.isEmpty()) {
                continue;
            }
            queries.add(dsl.insertInto(table.table()).set(toFieldMap(table, values)));
        }
        if (!queries.isEmpty()) {
            dsl.batch(queries).execute();
        }
    }

    /** 按 id 选择性更新（跳过 null 字段），自动刷新 updated_at。 */
    public static <T> void updateById(DSLContext dsl, SqlTables.TableRef table, Long id, T pojo) {
        Map<String, Object> values = columnValues(pojo, table);
        putIfPresent(values, table, "updated_at", Timestamp.valueOf(LocalDateTime.now()));
        if (values.isEmpty()) {
            return;
        }
        dsl.update(table.table())
                .set(toFieldMap(table, values))
                .where(withTenant(table, table.field("id", Long.class).eq(id)))
                .execute();
    }

    /**
     * 按 id 更新，允许把指定列显式置为 NULL。
     * <p>{@link #updateById} 出于「不覆盖未传字段」的考虑会跳过 null，
     * 但「解绑手机号/邮箱」这类语义<b>必须</b>把列清空，故单独提供本方法。
     *
     * @param nullColumns 需要置空（NULL）的列名集合
     */
    public static <T> void updateByIdWithNulls(DSLContext dsl, SqlTables.TableRef table, Long id,
                                              T pojo, Set<String> nullColumns) {
        Map<String, Object> values = columnValues(pojo, table);
        // 先移除这些列的 null 值（避免与显式置空冲突），再统一按 NULL 写入
        Set<String> targets = new HashSet<>();
        for (String col : nullColumns) {
            if (table.has(col)) {
                targets.add(col);
                values.remove(col);
            }
        }
        for (String col : targets) {
            values.put(col, null);
        }
        putIfPresent(values, table, "updated_at", Timestamp.valueOf(LocalDateTime.now()));
        if (values.isEmpty()) {
            return;
        }
        dsl.update(table.table())
                .set(toFieldMap(table, values))
                .where(withTenant(table, table.field("id", Long.class).eq(id)))
                .execute();
    }

    /**
     * 按 id 窄列更新：仅写入 {@code columns} 中显式给出的列，自动刷新 {@code updated_at}。
     *
     * <p>{@link #updateById} 会把读入 POJO 的所有非 null 字段写回，在「读-改-写」场景下
     * 会用旧快照覆盖并发更新的 {@code token_version} / {@code failed_login_count} / {@code version}。
     * 本方法只更新调用方明确列出的列，并允许传 null 显式置空，避免并发回退。</p>
     */
    public static void updateColumns(DSLContext dsl, SqlTables.TableRef table, Long id,
                                     Map<String, Object> columns) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (columns != null) {
            columns.forEach((column, value) -> {
                if (table.has(column) && !"id".equals(column)) {
                    values.put(column, normalize(value));
                }
            });
        }
        putIfPresent(values, table, "updated_at", Timestamp.valueOf(LocalDateTime.now()));
        if (values.isEmpty()) {
            return;
        }
        dsl.update(table.table())
                .set(toFieldMap(table, values))
                .where(withTenant(table, table.field("id", Long.class).eq(id)))
                .execute();
    }

    /**
     * 按 id 删除。logical=true 且表含 deleted 列时走逻辑删除（deleted=1），否则物理删除。
     * （sys_api_resource 等无 deleted 列的表保持物理删除语义，与迁移前一致。）
     */
    public static void delete(DSLContext dsl, SqlTables.TableRef table, Long id, boolean logical) {
        if (logical && table.has("deleted")) {
            dsl.update(table.table())
                    .set(table.field("deleted", Integer.class), 1)
                    .set(table.field("updated_at", Timestamp.class), Timestamp.valueOf(LocalDateTime.now()))
                    .where(withTenant(table, table.field("id", Long.class).eq(id)))
                    .execute();
        } else {
            dsl.deleteFrom(table.table())
                    .where(withTenant(table, table.field("id", Long.class).eq(id)))
                    .execute();
        }
    }

    /** 按单列等值删除（用于关联表的重建式赋值）。按值类型选择字段类型，保证参数绑定正确。 */
    public static void deleteByColumn(DSLContext dsl, SqlTables.TableRef table, String column, Object value) {
        if (value == null || !table.has(column)) {
            return;
        }
        Condition base;
        if (value instanceof Long lv) {
            base = table.field(column, Long.class).eq(lv);
        } else if (value instanceof String sv) {
            base = table.field(column, String.class).eq(sv);
        } else {
            base = table.field(column, Object.class).eq(value);
        }
        dsl.deleteFrom(table.table()).where(withTenant(table, base)).execute();
    }

    // ------------------------------------------------------------------
    // 读取：替代 selectOne / selectById / selectList / selectCount / selectPage
    // ------------------------------------------------------------------

    /** 逻辑删除谓词：表含 deleted 列时追加 deleted = 0；否则返回恒真条件。 */
    public static Condition notDeleted(SqlTables.TableRef table) {
        return table.has("deleted")
                ? table.field("deleted", Integer.class).eq(0)
                : DSL.trueCondition();
    }

    /** 按条件查询单条记录并映射为 POJO；无结果返回 null。 */
    public static <E> E fetchOne(DSLContext dsl, SqlTables.TableRef table, Class<E> type, Condition cond) {
        return scopedSelect(dsl, table, cond).fetchOne(new SnakeRecordMapper<>(type));
    }

    /** 按 id 查询单条记录（含逻辑删除过滤）。 */
    public static <E> E fetchById(DSLContext dsl, SqlTables.TableRef table, Class<E> type, Long id) {
        if (!table.has("id")) {
            return null;
        }
        Condition idCond = DSL.and(notDeleted(table), table.field("id", Long.class).eq(id));
        return scopedSelect(dsl, table, idCond).fetchOne(new SnakeRecordMapper<>(type));
    }

    /** 按条件查询列表。 */
    public static <E> List<E> fetchList(DSLContext dsl, SqlTables.TableRef table, Class<E> type,
                                        Condition cond) {
        return scopedSelect(dsl, table, cond).fetch(new SnakeRecordMapper<>(type));
    }

    /** 按条件查询列表并排序。 */
    public static <E> List<E> fetchList(DSLContext dsl, SqlTables.TableRef table, Class<E> type,
                                        Condition cond, OrderField<?>... orderBy) {
        if (orderBy == null || orderBy.length == 0) {
            return fetchList(dsl, table, type, cond);
        }
        return scopedSelect(dsl, table, cond).orderBy(orderBy)
                .fetch(new SnakeRecordMapper<>(type));
    }

    /**
     * 按条件查询列表并排序，限制条数。
     *
     * <p>limit 下推至 SQL：避免「先全量拉取再在内存里截断」在大表上把数万行拖进堆内
     * （监控历史采样等场景）。limit 非法时按 1 处理，上限钳 1000。</p>
     */
    public static <E> List<E> fetchTop(DSLContext dsl, SqlTables.TableRef table, Class<E> type,
                                       Condition cond, int limit, OrderField<?>... orderBy) {
        int n = Math.min(Math.max(limit, 1), 1000);
        if (orderBy == null || orderBy.length == 0) {
            return scopedSelect(dsl, table, cond).limit(n)
                    .fetch(new SnakeRecordMapper<>(type));
        }
        return scopedSelect(dsl, table, cond).orderBy(orderBy).limit(n)
                .fetch(new SnakeRecordMapper<>(type));
    }

    /**
     * 按条件查询列表并排序，限制条数（允许超过 {@link #fetchTop} 的 1000 硬上限）。
     *
     * <p>用于机构树等「需大体量但必须设防」的场景：下推 {@code LIMIT} 避免异常数据增长时把全表
     * 拖入堆内造成 OOM（与 P4「role/org 全量加载无分页」整改一致）。调用方应关注返回量是否触顶
     * （触顶即可能不完整）。limit 非法时按 1 处理，不做额外钳制。</p>
     */
    public static <E> List<E> fetchListBounded(DSLContext dsl, SqlTables.TableRef table, Class<E> type,
                                               Condition cond, int limit, OrderField<?>... orderBy) {
        int n = Math.max(limit, 1);
        if (orderBy == null || orderBy.length == 0) {
            return scopedSelect(dsl, table, cond).limit(n)
                    .fetch(new SnakeRecordMapper<>(type));
        }
        return scopedSelect(dsl, table, cond).orderBy(orderBy).limit(n)
                .fetch(new SnakeRecordMapper<>(type));
    }

    /** 按条件统计数量。 */
    public static long count(DSLContext dsl, SqlTables.TableRef table, Condition cond) {
        Long total = dsl.selectCount().from(table.table()).where(withTenant(table, cond)).fetchOne(0, long.class);
        return total == null || total <= 0L ? 0L : total;
    }

    /** 分页查询（count + limit/offset），等价于 MyBatis-Plus 的 selectPage。 */
    public static <E> PageResult<E> page(DSLContext dsl, SqlTables.TableRef table, Class<E> type,
                                         Condition cond, PageQuery q, OrderField<?>... orderBy) {
        long total = count(dsl, table, cond);
        int size = Math.min(Math.max(q.size(), 1), PageQuery.MAX_SIZE);
        long offset = (long) (q.page() - 1) * size;
        // 越界页直接返回空页，避免 count 已确认无数据仍发起无效 SELECT 并扩大 offset 转换风险
        if (total == 0L || offset >= total) {
            return new PageResult<>(q.page(), size, total, List.of());
        }
        SelectConditionStep<Record> step = scopedSelect(dsl, table, cond);
        List<E> records;
        if (orderBy != null && orderBy.length > 0) {
            records = step.orderBy(orderBy)
                    .limit(size).offset(offset)
                    .fetch(new SnakeRecordMapper<>(type));
        } else {
            records = step.limit(size).offset(offset)
                    .fetch(new SnakeRecordMapper<>(type));
        }
        return new PageResult<>(q.page(), size, total, records);
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    /**
     * 租户隔离装饰（M19 P3）：仅当强制隔离生效时，向给定条件追加 {@code tenant_id = currentTenantId()}。
     *
     * <p><b>生效条件</b>（全部满足才追加）：{@code app.tenant.enforce=true} 且目标表需隔离（非平台维表）
     * 且当前线程已设置租户作用域；否则原样返回条件，保证与既有单租户逻辑零回归。</p>
     *
     * <p>目标表若不存在 {@code tenant_id} 列，视为无需隔离，原样返回（避免无列场景 NPE）。</p>
     */
    public static Condition withTenant(SqlTables.TableRef table, Condition cond) {
        if (!TenantEnforcement.shouldEnforce(table.name()) || !table.has("tenant_id")) {
            return cond;
        }
        Condition tenantCond = table.field("tenant_id", Long.class).eq(TenantEnforcement.currentTenantId());
        return (cond == null) ? tenantCond : cond.and(tenantCond);
    }

    /**
     * 应用自动填充列（id / tenant_id / deleted / version / created_at / updated_at），
     * 与 {@link #insert} 保持一致；id 回填至 POJO 后返回，供批量场景复用。
     *
     * <p>抽取自 {@code insert} / {@code batchInsert} 的重复片段，保证单条/批量写入口径同源：
     * 主键由 {@link IdGenerator} 统一生成并回填；租户列依据强制隔离开关写入当前租户或平台租户 0。</p>
     */
    private static <T> void fillAutoColumns(T pojo, SqlTables.TableRef table, Map<String, Object> values) {
        // 主键回填：与 MyBatis-Plus 的 ASSIGN_ID 行为一致，写入后 POJO 可拿到 id
        Long id = IdGenerator.nextId();
        setIdIfPresent(pojo, id);
        putIfPresent(values, table, "id", id);
        // 租户隔离：enforce 开启且当前表需隔离时强制覆写为当前租户（禁止 POJO 伪造其他租户）；
        // 否则维持既有行为（平台租户 0，仅在 POJO 未显式赋值时填充）
        if (TenantEnforcement.shouldEnforce(table.name()) && table.has("tenant_id")) {
            values.put("tenant_id", normalize(TenantEnforcement.currentTenantId()));
        } else {
            putIfPresent(values, table, "tenant_id", 0L);
        }
        putIfPresent(values, table, "deleted", 0);
        putIfPresent(values, table, "version", 0);
        putIfPresent(values, table, "created_at", Timestamp.valueOf(LocalDateTime.now()));
        putIfPresent(values, table, "updated_at", Timestamp.valueOf(LocalDateTime.now()));
    }

    /**
     * 租户隔离的 SELECT 起点：等价于 {@code dsl.selectFrom(table.table()).where(withTenant(table, cond))}。
     * 集中封装「租户作用域装饰」，消除各读取方法中重复的 {@code table.table()).where(withTenant(...))} 片段。
     */
    private static SelectConditionStep<Record> scopedSelect(DSLContext dsl, SqlTables.TableRef table, Condition cond) {
        return dsl.selectFrom(table.table()).where(withTenant(table, cond));
    }

    /** 按列名收集 POJO 非 null 属性（跳过 id，由主键生成器统一处理）。 */
    private static <T> Map<String, Object> columnValues(T pojo, SqlTables.TableRef table) {
        Map<String, Object> map = new LinkedHashMap<>();
        try {
            for (PropertyDescriptor pd : Introspector.getBeanInfo(pojo.getClass()).getPropertyDescriptors()) {
                String prop = pd.getName();
                if ("class".equals(prop) || "id".equals(prop)) {
                    continue;
                }
                Method getter = pd.getReadMethod();
                if (getter == null) {
                    continue;
                }
                Object value = getter.invoke(pojo);
                // NOT_NULL 策略：null 不进入 SQL，交由数据库默认值处理
                if (value == null) {
                    continue;
                }
                String column = SnakeRecordMapper.toSnake(prop);
                if (!table.has(column)) {
                    continue;
                }
                map.put(column, normalize(value));
            }
        } catch (ReflectiveOperationException | IntrospectionException e) {
            throw new IllegalStateException("读取 POJO 属性失败: " + pojo.getClass().getName(), e);
        }
        return map;
    }

    /** 列名 → 类型化字段。字段类型取值的运行时类型，保证 JDBC 绑定正确。 */
    private static Map<Field<?>, Object> toFieldMap(SqlTables.TableRef table, Map<String, Object> byColumn) {
        Map<Field<?>, Object> map = new LinkedHashMap<>();
        byColumn.forEach((column, value) -> {
            Class<?> type = (value == null) ? Object.class : value.getClass();
            map.put(table.field(column, type), value);
        });
        return map;
    }

    /** 自动填充：列存在且 POJO 未显式赋值（或值为 null）时才填入。 */
    private static void putIfPresent(Map<String, Object> byColumn, SqlTables.TableRef table,
                                     String column, Object value) {
        if (!table.has(column)) {
            return;
        }
        if (byColumn.containsKey(column) && byColumn.get(column) != null) {
            return;
        }
        byColumn.put(column, normalize(value));
    }

    /** 将生成的主键回填到 POJO（存在 setId(Long) 时）。复合主键关联表无此方法，静默跳过。 */
    private static void setIdIfPresent(Object pojo, Long id) {
        if (id == null) {
            return;
        }
        try {
            Method setter = pojo.getClass().getMethod("setId", Long.class);
            setter.invoke(pojo, id);
        } catch (NoSuchMethodException ignored) {
            // 无主键的关联表，忽略
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("回填主键失败: " + pojo.getClass().getName(), e);
        }
    }

    /** Java 时间类型 → JDBC 类型，便于动态 DSL 正确绑定。 */
    private static Object normalize(Object value) {
        if (value instanceof LocalDateTime ldt) {
            return Timestamp.valueOf(ldt);
        }
        if (value instanceof LocalDate ld) {
            return Date.valueOf(ld);
        }
        return value;
    }
}
