package com.acme.scaffold.system.maskstrategy.application;
import com.acme.scaffold.common.api.dto.PageQuery;
import com.acme.scaffold.common.api.dto.PageResult;

import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.event.EventPublishers;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.common.sensitive.SensitiveMasker;
import com.acme.scaffold.common.sensitive.SensitiveType;
import com.acme.scaffold.common.util.MergeFields;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.FetchSupport;
import com.acme.scaffold.mybatis.dsl.SqlSorts;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.system.maskstrategy.domain.model.SysMaskStrategyDO;
import com.acme.scaffold.system.maskstrategy.domain.rule.MaskStrategyRules;
import com.acme.scaffold.system.maskstrategy.dto.CreateMaskStrategyRequest;
import com.acme.scaffold.system.maskstrategy.dto.MaskStrategyView;
import com.acme.scaffold.system.maskstrategy.dto.UpdateMaskStrategyRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 脱敏策略中心应用服务（V46 脱敏策略中心）。
 *
 * <p><b>双数据源</b>：管理面（page/list/get）直接查库，覆盖全部状态（含停用）；解析面
 * （{@link #activeStrategies}）走按租户缓存的「启用中」策略列表，供 {@link MaskStrategyResolver}
 * 在序列化/导出前高频命中，避免每次请求回查数据库。任一写操作事务提交后全量失效各租户缓存。</p>
 *
 * <p><b>默认安全回落</b>：解析面未命中策略时，{@code MaskStrategyResolver} 按调用方声明的
 * {@code SensitiveType} 默认掩码——与既有视图层脱敏口径一致，绝不因「未配置策略」而泄漏明文。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MaskStrategyService {

    /** 排序白名单：客户端字段名 → 数据库列名（白名单外忽略，防 ORDER BY 注入）。 */
    private static final Map<String, String> SORT_FIELDS = SqlSorts.whitelist(
            "id", "id",
            "strategyCode", "strategy_code",
            "strategyName", "strategy_name",
            "fieldKey", "field_key",
            "sensitiveType", "sensitive_type",
            "priority", "priority",
            "enabled", "enabled",
            "createdAt", "created_at");

    private final DSLContext dsl;

    // ------------------------------------------------------------------
    // 解析面缓存（按租户）：启用中策略列表。写操作即时失效。
    // ------------------------------------------------------------------

    private final Map<Long, List<SysMaskStrategyDO>> activeCache = new ConcurrentHashMap<>();
    private final AtomicLong cacheVersion = new AtomicLong(0);
    /** 代次读取与失效清空的共同锁，防止新代次读到清空前的旧缓存。 */
    private final Object cacheLock = new Object();

    /**
     * 取某租户「启用中」的策略列表（按租户缓存，首次访问惰性加载）。
     * 解析面只关心启用项，停用项不进入命中集合。
     */
    public List<SysMaskStrategyDO> activeStrategies(long tenantId) {
        long version;
        List<SysMaskStrategyDO> cached;
        synchronized (cacheLock) {
            version = cacheVersion.get();
            cached = activeCache.get(tenantId);
        }
        if (cached != null) {
            return cached;
        }
        List<SysMaskStrategyDO> loaded = loadActive(tenantId);
        // 写操作提交后的失效可能发生在回源期间：仅当代次未变才允许回填
        if (cacheVersion.get() == version) {
            activeCache.putIfAbsent(tenantId, loaded);
            // putIfAbsent 与失效清空的 TOCTOU 窗口：写后复核代次并撤销过期回填
            if (cacheVersion.get() != version) {
                activeCache.remove(tenantId, loaded);
            }
        }
        return loaded;
    }

    private List<SysMaskStrategyDO> loadActive(long tenantId) {
        Condition cond = DSL.and(SqlWriters.notDeleted(SqlTables.MASK_STRATEGY),
                SqlTables.MASK_STRATEGY.field("enabled", Integer.class).eq(1),
                SqlTables.MASK_STRATEGY.field("tenant_id", Long.class).eq(tenantId));
        return SqlWriters.fetchList(dsl, SqlTables.MASK_STRATEGY, SysMaskStrategyDO.class, cond);
    }

    /** 全量失效（写操作提交后及管理端点主动触发）：策略可能跨租户生效，按租户局部失效会漏清非 0 租户。 */
    public long refreshCache() {
        // 递增代次与清空在同一锁内原子完成：旧代次不得回填，新代次不得读到清空前的旧缓存
        synchronized (cacheLock) {
            long next = cacheVersion.incrementAndGet();
            activeCache.clear();
            return next;
        }
    }

    /**
     * 脱敏效果预览：复用 {@link SensitiveMasker#mask} 单一数据源，避免前端重写掩码逻辑导致口径漂移。
     *
     * <p>纯计算、不落库、不读缓存；非法脱敏类型直接拒绝（400），由调用方（编辑弹窗）即时修正。</p>
     *
     * @param sensitiveType 脱敏类型（枚举名，大小写不敏感；null/非法拒绝）
     * @param sampleValue    待脱敏示例值（可为空，空值原样返回）
     * @return 脱敏后的示例值
     */
    public String previewMask(String sensitiveType, String sampleValue) {
        SensitiveType type = MaskStrategyRules.parseSensitiveType(sensitiveType);
        if (type == null) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "脱敏类型非法");
        }
        return SensitiveMasker.mask(sampleValue, type);
    }

    /** 当前缓存版本（便于观测与测试）。 */
    public long cacheVersion() {
        return cacheVersion.get();
    }

    // ------------------------------------------------------------------
    // 管理面查询
    // ------------------------------------------------------------------

    public PageResult<MaskStrategyView> page(int page, int size, String fieldKey,
                                            String sensitiveType, Boolean enabled,
                                            String sortField, String sortDirection) {
        Condition cond = buildCondition(fieldKey, sensitiveType, enabled);
        var query = PageQuery.of(page, size, sortField, sortDirection);
        PageResult<SysMaskStrategyDO> raw = SqlWriters.page(dsl, SqlTables.MASK_STRATEGY,
                SysMaskStrategyDO.class, cond, query,
                SqlSorts.resolve(SqlTables.MASK_STRATEGY, query, SORT_FIELDS,
                        SqlTables.MASK_STRATEGY.field("priority", Integer.class).desc(),
                        SqlTables.MASK_STRATEGY.field("id", Long.class).desc()));
        return PageResult.of(raw.page(), raw.size(), raw.total(),
                raw.records().stream().map(MaskStrategyView::of).toList());
    }

    /** 全部策略（含停用，按 id 升序，供前端下拉/全量联动）。 */
    public List<MaskStrategyView> list() {
        List<SysMaskStrategyDO> rows = SqlWriters.fetchList(dsl, SqlTables.MASK_STRATEGY,
                SysMaskStrategyDO.class, SqlWriters.notDeleted(SqlTables.MASK_STRATEGY),
                SqlTables.MASK_STRATEGY.field("id", Long.class).asc());
        return rows.stream().map(MaskStrategyView::of).toList();
    }

    public MaskStrategyView get(Long id) {
        return MaskStrategyView.of(requireById(id));
    }

    // ------------------------------------------------------------------
    // 写操作
    // ------------------------------------------------------------------

    /** 创建策略：结构校验 + 编码唯一性校验，通过后落库并失效缓存。 */
    public Long create(CreateMaskStrategyRequest req) {
        List<String> errors = MaskStrategyRules.validate(req.strategyCode(), req.strategyName(),
                req.fieldKey(), req.sensitiveType(), req.applyScope(), req.exemptRoles(), req.priority());
        if (!errors.isEmpty()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, String.join("；", errors));
        }
        if (existsByCode(req.strategyCode())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "策略编码已存在");
        }
        SysMaskStrategyDO d = new SysMaskStrategyDO();
        d.setStrategyCode(req.strategyCode());
        d.setStrategyName(req.strategyName());
        d.setFieldKey(req.fieldKey());
        d.setSensitiveType(MaskStrategyRules.normalizeSensitiveType(req.sensitiveType()));
        d.setApplyScope(MaskStrategyRules.normalizeScope(req.applyScope()) == null
                ? MaskStrategyRules.DEFAULT_SCOPE : MaskStrategyRules.normalizeScope(req.applyScope()));
        d.setExemptRoles(req.exemptRoles());
        d.setPriority(req.priority() != null ? req.priority() : 0);
        d.setEnabled(req.enabled() != null && req.enabled() ? 1 : 0);
        d.setRemark(req.remark());
        try {
            SqlWriters.insert(dsl, SqlTables.MASK_STRATEGY, d);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            // 并发创建同编码由 uk_tenant_code 仲裁，与前置查重同口径返回 409
            throw BusinessException.conflict("策略编码已存在");
        }
        EventPublishers.runAfterCommit(this::refreshCache);
        return d.getId();
    }

    /**
     * 更新策略：仅传入的非空字段参与更新；以「合并后的完整值」做结构校验，
     * 编码变更时再做唯一性校验，保证部分更新后仍满足策略契约。
     */
    public void update(Long id, UpdateMaskStrategyRequest req) {
        SysMaskStrategyDO existing = requireById(id);
        String code = MergeFields.orKeep(req::strategyCode, existing::getStrategyCode);
        String name = MergeFields.orKeep(req::strategyName, existing::getStrategyName);
        String fieldKey = MergeFields.orKeep(req::fieldKey, existing::getFieldKey);
        String type = MergeFields.orKeep(req::sensitiveType, existing::getSensitiveType);
        String scope = MergeFields.orKeep(req::applyScope, existing::getApplyScope);
        String exempt = MergeFields.orKeep(req::exemptRoles, existing::getExemptRoles);
        Integer priority = MergeFields.orKeep(req::priority, existing::getPriority);
        List<String> errors = MaskStrategyRules.validate(
                code, name, fieldKey, type, scope, exempt, priority);
        if (!errors.isEmpty()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, String.join("；", errors));
        }
        if (req.strategyCode() != null && !req.strategyCode().equals(existing.getStrategyCode())
                && existsByCode(req.strategyCode())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "策略编码已存在");
        }
        SysMaskStrategyDO patch = new SysMaskStrategyDO();
        if (req.strategyCode() != null) {
            patch.setStrategyCode(req.strategyCode());
        }
        if (req.strategyName() != null) {
            patch.setStrategyName(req.strategyName());
        }
        if (req.fieldKey() != null) {
            patch.setFieldKey(req.fieldKey());
        }
        if (req.sensitiveType() != null) {
            patch.setSensitiveType(MaskStrategyRules.normalizeSensitiveType(req.sensitiveType()));
        }
        if (req.applyScope() != null) {
            patch.setApplyScope(MaskStrategyRules.normalizeScope(req.applyScope()));
        }
        if (req.exemptRoles() != null) {
            patch.setExemptRoles(req.exemptRoles());
        }
        if (req.priority() != null) {
            patch.setPriority(req.priority());
        }
        if (req.enabled() != null) {
            patch.setEnabled(req.enabled() ? 1 : 0);
        }
        if (req.remark() != null) {
            patch.setRemark(req.remark());
        }
        try {
            SqlWriters.updateById(dsl, SqlTables.MASK_STRATEGY, id, patch);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            // 并发修改编码撞唯一键时与前置查重同口径返回 409
            throw BusinessException.conflict("策略编码已存在");
        }
        EventPublishers.runAfterCommit(this::refreshCache);
    }

    /** 删除策略（逻辑删除，便于审计与恢复）。 */
    public void delete(Long id) {
        SysMaskStrategyDO existing = requireById(id);
        // 墓碑行仍占用 uk_tenant_code：先给编码加墓碑后缀释放唯一键，保证同编码可重建
        String suffix = "_del_" + id;
        String code = existing.getStrategyCode();
        String tombstoneCode = code.length() + suffix.length() > 64
                ? code.substring(0, 64 - suffix.length()) + suffix
                : code + suffix;
        SysMaskStrategyDO patch = new SysMaskStrategyDO();
        patch.setStrategyCode(tombstoneCode);
        SqlWriters.updateById(dsl, SqlTables.MASK_STRATEGY, id, patch);
        SqlWriters.delete(dsl, SqlTables.MASK_STRATEGY, id, true);
        EventPublishers.runAfterCommit(this::refreshCache);
    }

    /** 启停策略。 */
    public void toggle(Long id, boolean enabled) {
        requireById(id);
        SysMaskStrategyDO patch = new SysMaskStrategyDO();
        patch.setEnabled(enabled ? 1 : 0);
        SqlWriters.updateById(dsl, SqlTables.MASK_STRATEGY, id, patch);
        EventPublishers.runAfterCommit(this::refreshCache);
    }

    // ------------------------------------------------------------------
    // 内部方法
    // ------------------------------------------------------------------

    private SysMaskStrategyDO requireById(Long id) {
        SysMaskStrategyDO d = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, SqlTables.MASK_STRATEGY, SysMaskStrategyDO.class, id), "脱敏策略不存在");
        return d;
    }

    private boolean existsByCode(String code) {
        return fetchByCode(code) != null;
    }

    private SysMaskStrategyDO fetchByCode(String code) {
        return SqlWriters.fetchOne(dsl, SqlTables.MASK_STRATEGY, SysMaskStrategyDO.class,
                DSL.and(SqlWriters.notDeleted(SqlTables.MASK_STRATEGY),
                        SqlTables.MASK_STRATEGY.field("strategy_code", String.class).eq(code)));
    }

    /** 统一筛选条件：逻辑删除恒成立；字段键/脱敏类型/启用状态按需收敛。 */
    private Condition buildCondition(String fieldKey, String sensitiveType, Boolean enabled) {
        List<Condition> conds = new ArrayList<>();
        conds.add(SqlWriters.notDeleted(SqlTables.MASK_STRATEGY));
        if (StringUtils.hasText(fieldKey)) {
            conds.add(SqlTables.MASK_STRATEGY.field("field_key", String.class).eq(fieldKey.trim()));
        }
        String st = MaskStrategyRules.normalizeSensitiveType(sensitiveType);
        if (st != null) {
            conds.add(SqlTables.MASK_STRATEGY.field("sensitive_type", String.class).eq(st));
        }
        if (enabled != null) {
            conds.add(SqlTables.MASK_STRATEGY.field("enabled", Integer.class).eq(enabled ? 1 : 0));
        }
        return DSL.and(conds);
    }
}
