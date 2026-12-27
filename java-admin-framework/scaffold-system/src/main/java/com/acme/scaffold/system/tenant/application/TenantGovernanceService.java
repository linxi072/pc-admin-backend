package com.acme.scaffold.system.tenant.application;

import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.Field;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.mybatis.dsl.TenantTables;
import com.acme.scaffold.system.tenant.domain.model.SysTenantDO;
import com.acme.scaffold.system.tenant.dto.TenantDataOverview;
import java.util.ArrayList;
import java.util.HashMap;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

/**
 * 租户治理服务（M19 正式立项 / 平台跨租户治理通道）。
 *
 * <p>平台管理员在 {@code @TenantIgnorable} 跨租户旁路作用域下调用，对全部业务表执行
 * 跨租户的数据操作（总览 / 归位 / 迁移）。所有写操作仅作用于业务表，平台维表恒不动。</p>
 *
 * <p>本服务不依赖 {@code enforce} 开关：无论隔离是否开启，均通过旁路作用域获得全量可见性，
 * 从而保证「开启隔离后仍可对历史/跨租户数据执行治理」。</p>
 */
@Service
public class TenantGovernanceService {
    private static final SqlTables.TableRef USER = SqlTables.SYS_USER;

    private final DSLContext dsl;

    private static final SqlTables.TableRef TN = SqlTables.SYS_TENANT;

    public TenantGovernanceService(DSLContext dsl) {
        this.dsl = dsl;
    }

    /**
     * 跨租户数据总览：遍历每个租户，统计其在各业务表的行数。
     *
     * @return 按租户聚合的行数快照（含各表明细与合计）
     */
    public List<TenantDataOverview> dataOverview() {
        List<SysTenantDO> tenants = SqlWriters.fetchList(dsl, TN,
                SysTenantDO.class, DSL.trueCondition());
        List<TenantDataOverview> result = new ArrayList<>();
        for (SysTenantDO t : tenants) {
            Map<String, Long> counts = new LinkedHashMap<>();
            for (var ref : TenantTables.businessTableRefs()) {
                if (!ref.has("tenant_id")) {
                    continue;
                }
                Condition cond = DSL.and(SqlWriters.notDeleted(ref),
                        ref.field("tenant_id", Long.class).eq(t.getId()));
                long c = SqlWriters.count(dsl, ref, cond);
                counts.put(ref.name(), c);
            }
            result.add(new TenantDataOverview(t.getId(), t.getTenantName(), sum(counts), counts));
        }
        return result;
    }

    /**
     * 存量数据归位：将全部业务表中 {@code tenant_id != targetTenantId} 的行归位到目标租户。
     *
     * <p><b>安全约束</b>：目标租户必须存在且处于启用状态，否则拒绝执行——否则一次误调用
     * （如 {@code targetTenantId=999}）会把所有业务表的全部数据归位到不存在的租户，
     * 造成无法回滚的数据损坏。仅处理未逻辑删除的行。</p>
     *
     * @param targetTenantId 目标租户 ID
     * @return 受影响行数合计
     */
    @Transactional(rollbackFor = Exception.class)
    public int backfill(long targetTenantId) {
        requireUsableTenant(targetTenantId);
        int affected = 0;
        for (var ref : TenantTables.businessTableRefs()) {
            if (!ref.has("tenant_id")) {
                continue;
            }
            int n = dsl.update(ref.table())
                    .set(ref.field("tenant_id", Long.class), targetTenantId)
                    .where(ref.field("tenant_id", Long.class).ne(targetTenantId)
                            .and(SqlWriters.notDeleted(ref)))
                    .execute();
            affected += n;
        }
        return affected;
    }

    /**
     * 跨租户数据迁移：将指定业务表中 {@code tenant_id = fromTenantId} 的行迁移到 {@code toTenantId}。
     *
     * <p><b>安全约束</b>：源租户与目标租户均须存在且处于启用状态；仅处理未逻辑删除的行。</p>
     *
     * @param fromTenantId 源租户 ID
     * @param toTenantId   目标租户 ID
     * @param tables       限定表名集合（空表示全部业务表）
     * @return 受影响行数合计
     */
    @Transactional(rollbackFor = Exception.class)
    public int reassign(long fromTenantId, long toTenantId, List<String> tables) {
        requireUsableTenant(fromTenantId);
        requireUsableTenant(toTenantId);
        int affected = 0;
        for (var ref : TenantTables.businessTableRefs()) {
            if (!ref.has("tenant_id")) {
                continue;
            }
            if (!CollectionUtils.isEmpty(tables) && !tables.contains(ref.name())) {
                continue;
            }
            int n = dsl.update(ref.table())
                    .set(ref.field("tenant_id", Long.class), toTenantId)
                    .where(ref.field("tenant_id", Long.class).eq(fromTenantId)
                            .and(SqlWriters.notDeleted(ref)))
                    .execute();
            affected += n;
        }
        return affected;
    }

    /**
     * 校验目标租户存在、未删除且处于启用状态；不满足时抛业务异常，避免把数据归位到不存在的租户。
     */
    private void requireUsableTenant(long tenantId) {
        SysTenantDO tenant = SqlWriters.fetchOne(dsl, TN, SysTenantDO.class,
                TN.field("id", Long.class).eq(tenantId).and(SqlWriters.notDeleted(TN)));
        if (tenant == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "租户不存在: " + tenantId);
        }
        if (!"ENABLED".equals(tenant.getStatus())) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                    "租户状态非启用，不可执行数据归位/迁移: " + tenantId);
        }
    }

    /**
     * 跨租户用户数统计：按 {@code tenant_id} 聚合 {@code sys_user} 行数（仅未删除）。
     *
     * <p>供运营总览展示每个租户的用户规模。本方法在跨租户旁路作用域内执行，
     * 与 {@link #dataOverview()} 同源，不依赖 {@code enforce} 开关。</p>
     *
     * @return key=租户 ID，value=用户数；表无 {@code tenant_id} 或异常时返回空 Map
     */
    public Map<Long, Long> userCountByTenant() {
        if (!USER.has("tenant_id")) {
            return Map.of();
        }
        Field<Long> tenantId = USER.field("tenant_id", Long.class);
        Field<Long> cnt = DSL.field("COUNT(*)", Long.class);
        Map<Long, Long> map = new HashMap<>();
        dsl.select(tenantId, cnt)
                .from(USER.table())
                .where(SqlWriters.notDeleted(USER))
                .groupBy(tenantId)
                .forEach(r -> map.put(r.get(tenantId), r.get(cnt)));
        return map;
    }

    private static long sum(Map<String, Long> counts) {
        long total = 0;
        for (Long v : counts.values()) {
            total += (v == null ? 0 : v);
        }
        return total;
    }
}
