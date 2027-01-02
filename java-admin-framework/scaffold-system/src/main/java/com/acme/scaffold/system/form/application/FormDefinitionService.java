package com.acme.scaffold.system.form.application;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.event.EventPublishers;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.common.tenant.TenantContext;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.FetchSupport;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.system.form.domain.model.FormDefinitionDO;
import com.acme.scaffold.system.form.domain.rule.FormSchemaRules;
import com.acme.scaffold.system.form.dto.CreateFormDefinitionRequest;
import com.acme.scaffold.system.form.dto.FormDefinitionView;
import com.acme.scaffold.system.form.dto.UpdateFormDefinitionRequest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 表单定义应用服务（V47 低代码表单试点 / M22 spike → M22 深化：表单定义管理 CRUD）。
 *
 * <p><b>只读面</b>（list / getByCode / getEnabledByCode）+ 按编码缓存沿用 spike 实现。</p>
 *
 * <p><b>管理写面</b>（create / update / delete，本期正式立项）：落库前经
 * {@link FormSchemaRules#validate} 校验 Schema 结构（version / title / fields / 字段键 / 类型白名单 /
 * options / 长度属性），并对 {@code form_code} 做租户内唯一性校验；写操作后统一
 * {@link #refreshCache()} 在事务提交后失效按编码缓存并递增失效代次，
 * 保证下发面不会命中写操作前的旧快照或回源旧读回填。绑定目标
 * {@code targetType} 须经 {@link FormSchemaRules#normalizeTargetType} 归一（NONE / BUSINESS_TABLE /
 * FORM_SUBMISSION），非法值整体拒绝不放行。</p>
 *
 * <p><b>下发前复核</b>：{@link #getEnabledByCode} 命中的定义会再跑一次
 * {@link FormSchemaRules#validate}，防止库中遗留非法 schema 被渲染面消费。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FormDefinitionService {

    private final DSLContext dsl;

    /** 按「租户 + 编码」缓存：表单定义带 tenant_id，单键 form_code 会跨租户串扰。 */
    private final Map<String, FormDefinitionDO> codeCache = new ConcurrentHashMap<>();
    /** 缓存失效代次：写操作提交后递增，阻止回源旧读回填覆盖新定义。 */
    private final AtomicLong cacheGeneration = new AtomicLong();
    /** 代次读取/回填与失效清空的共同锁，防止新代次读到清空前的旧缓存。 */
    private final Object cacheLock = new Object();

    /** 全部表单定义（含停用，按 id 升序，供前端选择器/全量联动）。 */
    public List<FormDefinitionView> list() {
        List<FormDefinitionDO> rows = SqlWriters.fetchList(dsl, SqlTables.FORM_DEFINITION,
                FormDefinitionDO.class, SqlWriters.notDeleted(SqlTables.FORM_DEFINITION),
                SqlTables.FORM_DEFINITION.field("id", Long.class).asc());
        return rows.stream().map(FormDefinitionView::of).toList();
    }

    /** 按 id 取表单定义（含停用；不存在抛 NOT_FOUND）。 */
    public FormDefinitionView getById(Long id) {
        FormDefinitionDO d = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, SqlTables.FORM_DEFINITION, FormDefinitionDO.class, id), "表单定义不存在");
        return FormDefinitionView.of(d);
    }

    /** 按编码取表单定义（含停用；不存在抛 NOT_FOUND）。 */
    public FormDefinitionView getByCode(String formCode) {
        return FormDefinitionView.of(requireByCode(formCode));
    }

    /** 按编码取「启用中」表单定义（渲染面入口；停用/不存在均抛 NOT_FOUND）。 */
    public FormDefinitionView getEnabledByCode(String formCode) {
        String key = cacheKey(formCode);
        long generation = -1L;
        FormDefinitionDO d = null;
        if (key != null) {
            synchronized (cacheLock) {
                generation = cacheGeneration.get();
                d = codeCache.get(key);
            }
        }
        if (d == null) {
            d = loadEnabledByCode(formCode);
            // 期间若发生写提交后的失效，不得将提交前的旧定义回填进缓存
            if (key != null && d != null && cacheGeneration.get() == generation) {
                codeCache.putIfAbsent(key, d);
                // putIfAbsent 与失效清空的 TOCTOU 窗口：写后复核代次并撤销过期回填
                if (cacheGeneration.get() != generation) {
                    codeCache.remove(key, d);
                }
            }
        }
        // 缓存可能来自写操作前的历史加载：停用态一律拒绝下发
        if (d == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "表单定义不存在或已停用");
        }
        // 下发前复核 Schema：库中遗留的非法定义不得被渲染面与提交校验消费
        List<String> errors = FormSchemaRules.validate(d.getSchemaJson());
        if (!errors.isEmpty()) {
            if (key != null) {
                codeCache.remove(key, d);
            }
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                    "表单定义 Schema 非法：" + String.join("；", errors));
        }
        return FormDefinitionView.of(d);
    }

    /** 缓存键绑定当前租户作用域；跨租户旁路下 SQL 不受 tenant_id 约束，禁用缓存避免污染。 */
    private String cacheKey(String formCode) {
        if (TenantContext.isBypass()) {
            return null;
        }
        long tenantId = TenantContext.isSet() ? TenantContext.requireTenantId() : 0L;
        return tenantId + ":" + formCode;
    }

    /** 全量失效缓存（写操作事务提交后及管理端点主动触发）。 */
    public void refreshCache() {
        synchronized (cacheLock) {
            cacheGeneration.incrementAndGet();
            codeCache.clear();
        }
    }

    // ------------------------------------------------------------------
    // 管理写面（M22 深化）
    // ------------------------------------------------------------------

    /** 创建表单定义：唯一性 + Schema 校验 + 绑定目标归一，写库后失效缓存。返回新记录 id。 */
    @Transactional
    public Long create(CreateFormDefinitionRequest req) {
        if (existsByCode(req.formCode())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "表单编码已存在");
        }
        List<String> errors = FormSchemaRules.validate(req.schemaJson());
        if (!errors.isEmpty()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                    "表单 Schema 非法：" + String.join("；", errors));
        }
        String target = FormSchemaRules.normalizeTargetType(req.targetType());
        if (target == null) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "绑定目标非法");
        }
        FormDefinitionDO d = new FormDefinitionDO();
        d.setFormCode(req.formCode());
        d.setFormName(req.formName());
        d.setSchemaJson(req.schemaJson());
        d.setTargetType(target);
        d.setEnabled(req.enabled() != null && req.enabled() ? 1 : 0);
        d.setRemark(req.remark());
        SqlWriters.insert(dsl, SqlTables.FORM_DEFINITION, d);
        EventPublishers.runAfterCommit(this::refreshCache);
        return d.getId();
    }

    /** 更新表单定义：存在性 + 编码唯一性（编码变更时）+ Schema 校验 + 绑定目标归一，写库后失效缓存。 */
    @Transactional
    public void update(Long id, UpdateFormDefinitionRequest req) {
        FormDefinitionDO existing = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, SqlTables.FORM_DEFINITION, FormDefinitionDO.class, id), "表单定义不存在");
        if (!existing.getFormCode().equals(req.formCode()) && existsByCode(req.formCode())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "表单编码已存在");
        }
        List<String> errors = FormSchemaRules.validate(req.schemaJson());
        if (!errors.isEmpty()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                    "表单 Schema 非法：" + String.join("；", errors));
        }
        String target = FormSchemaRules.normalizeTargetType(req.targetType());
        if (target == null) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "绑定目标非法");
        }
        FormDefinitionDO d = new FormDefinitionDO();
        d.setFormCode(req.formCode());
        d.setFormName(req.formName());
        d.setSchemaJson(req.schemaJson());
        d.setTargetType(target);
        d.setEnabled(req.enabled() != null ? (req.enabled() ? 1 : 0)
                : (existing.getEnabled() == null ? 0 : existing.getEnabled()));
        d.setRemark(req.remark());
        SqlWriters.updateById(dsl, SqlTables.FORM_DEFINITION, id, d);
        EventPublishers.runAfterCommit(this::refreshCache);
    }

    /** 删除表单定义（逻辑删除），写库后失效缓存。 */
    @Transactional
    public void delete(Long id) {
        FormDefinitionDO existing = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, SqlTables.FORM_DEFINITION, FormDefinitionDO.class, id), "表单定义不存在");
        SqlWriters.delete(dsl, SqlTables.FORM_DEFINITION, id, true);
        EventPublishers.runAfterCommit(this::refreshCache);
    }

    // ------------------------------------------------------------------
    // 内部方法
    // ------------------------------------------------------------------

    private boolean existsByCode(String formCode) {
        return SqlWriters.count(dsl, SqlTables.FORM_DEFINITION,
                DSL.and(SqlWriters.notDeleted(SqlTables.FORM_DEFINITION),
                        SqlTables.FORM_DEFINITION.field("form_code", String.class).eq(formCode))) > 0;
    }

    private FormDefinitionDO loadEnabledByCode(String formCode) {
        Condition cond = DSL.and(SqlWriters.notDeleted(SqlTables.FORM_DEFINITION),
                SqlTables.FORM_DEFINITION.field("form_code", String.class).eq(formCode),
                SqlTables.FORM_DEFINITION.field("enabled", Integer.class).eq(1));
        return SqlWriters.fetchOne(dsl, SqlTables.FORM_DEFINITION, FormDefinitionDO.class, cond);
    }

    private FormDefinitionDO requireByCode(String formCode) {
        FormDefinitionDO d = SqlWriters.fetchOne(dsl, SqlTables.FORM_DEFINITION,
                FormDefinitionDO.class,
                DSL.and(SqlWriters.notDeleted(SqlTables.FORM_DEFINITION),
                        SqlTables.FORM_DEFINITION.field("form_code", String.class).eq(formCode)));
        if (d == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "表单定义不存在");
        }
        return d;
    }
}
