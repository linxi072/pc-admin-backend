package com.acme.scaffold.workbench.dashboard.service;

import com.acme.scaffold.common.api.domain.PageQuery;
import com.acme.scaffold.common.api.domain.PageResult;
import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.Field;
import com.acme.scaffold.mybatis.dsl.SqlSorts;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.workbench.dashboard.domain.model.DashboardTemplate;
import com.acme.scaffold.workbench.dashboard.domain.DashboardTemplateView;
import com.acme.scaffold.workbench.dashboard.domain.TemplateSaveRequest;
import com.acme.scaffold.workbench.dashboard.domain.TemplateUpdateRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 数据看板模板服务：模板 CRUD、配置（layout_json 以 JSON 字符串存储并经 Jackson 校验）、
 * 发布态流转（DRAFT / PUBLISHED / OFFLINE）与浏览计数。
 *
 * <p>持久化经 {@link SqlWriters}（动态 DSL），租户隔离由框架统一裁决；
 * 布局配置以 TEXT 承载，由前端约定结构、后端经 Jackson 仅做合法性校验（不做语义约束）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DashboardTemplateService {

    /** 列表可排序字段白名单：客户端字段名 → 数据库列名。 */
    private static final Map<String, String> TEMPLATE_SORT_FIELDS = SqlSorts.whitelist(
            "id", "id",
            "templateCode", "template_code",
            "templateName", "template_name",
            "status", "status",
            "viewCount", "view_count",
            "createdAt", "created_at");

    private static final SqlTables.TableRef T = SqlTables.DASHBOARD_TEMPLATE;

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /** 模板状态白名单：发布态流转 DRAFT（草稿）/ PUBLISHED（已发布）/ OFFLINE（已下线）。 */
    private static final Set<String> TEMPLATE_STATUSES = Set.of("DRAFT", "PUBLISHED", "OFFLINE");

    private final DSLContext dsl;
    private final SecurityContextFacade securityContextFacade;

    /** 创建模板；状态须在白名单内（缺省 DRAFT 草稿态），编码租户内唯一。 */
    @Transactional
    public Long create(TemplateSaveRequest req) {
        validateLayoutJson(req.getLayoutJson());
        validateStatus(req.getStatus());
        if (existsByCode(req.getTemplateCode())) {
            throw BusinessException.of(CommonErrorCode.CONFLICT, "看板模板编码已存在: " + req.getTemplateCode());
        }
        DashboardTemplate entity = new DashboardTemplate();
        entity.setTemplateCode(req.getTemplateCode());
        entity.setTemplateName(req.getTemplateName());
        entity.setDescription(req.getDescription());
        entity.setLayoutJson(req.getLayoutJson());
        entity.setStatus(req.getStatus() == null ? "DRAFT" : req.getStatus());
        entity.setViewCount(0L);
        entity.setCreatedBy(currentOperator());
        entity.setUpdatedBy(currentOperator());
        try {
            SqlWriters.insert(dsl, T, entity);
        } catch (DataIntegrityViolationException e) {
            // 并发同编码创建：应用层查重与插入的时间窗由唯一键
            // uk_dashboard_template_code_active(tenant_id, template_code_active) 兜底裁决，
            // 转换为与预校验一致的清晰 409。
            throw BusinessException.of(CommonErrorCode.CONFLICT,
                    "看板模板编码已存在: " + req.getTemplateCode());
        }
        return entity.getId();
    }

    /** 更新模板（按 id 选择性更新，null 字段不覆盖）；状态须在白名单内，改码时编码仍须租户内唯一。 */
    @Transactional
    public void update(TemplateUpdateRequest req) {
        DashboardTemplate existing = requireExisting(req.getId());
        validateLayoutJson(req.getLayoutJson());
        validateStatus(req.getStatus());
        boolean codeChanged = req.getTemplateCode() != null
                && !req.getTemplateCode().equals(existing.getTemplateCode());
        if (codeChanged && existsByCodeOther(req.getTemplateCode(), existing.getId())) {
            throw BusinessException.of(CommonErrorCode.CONFLICT,
                    "看板模板编码已存在: " + req.getTemplateCode());
        }
        existing.setTemplateCode(req.getTemplateCode());
        existing.setTemplateName(req.getTemplateName());
        existing.setDescription(req.getDescription());
        if (req.getLayoutJson() != null) {
            existing.setLayoutJson(req.getLayoutJson());
        }
        if (req.getStatus() != null) {
            existing.setStatus(req.getStatus());
        }
        existing.setUpdatedBy(currentOperator());
        try {
            SqlWriters.updateById(dsl, T, existing.getId(), existing);
        } catch (DataIntegrityViolationException e) {
            throw BusinessException.of(CommonErrorCode.CONFLICT,
                    "看板模板编码已存在: " + existing.getTemplateCode());
        }
    }

    /**
     * 发布模板：DRAFT / OFFLINE → PUBLISHED。
     */
    @Transactional
    public void publish(Long id) {
        DashboardTemplate existing = requireExisting(id);
        existing.setStatus("PUBLISHED");
        existing.setUpdatedBy(currentOperator());
        SqlWriters.updateById(dsl, T, existing.getId(), existing);
        log.info("看板模板已发布 templateId={} code={}", existing.getId(), existing.getTemplateCode());
    }

    /** 撤销发布：PUBLISHED → OFFLINE。 */
    @Transactional
    public void unpublish(Long id) {
        DashboardTemplate existing = requireExisting(id);
        existing.setStatus("OFFLINE");
        existing.setUpdatedBy(currentOperator());
        SqlWriters.updateById(dsl, T, existing.getId(), existing);
        log.info("看板模板已撤销发布 templateId={} code={}", existing.getId(), existing.getTemplateCode());
    }

    /**
     * 浏览计数自增条件（id + 租户装饰）。
     *
     * <p>历史缺陷：计数更新为裸 update 直改 sys_dashboard_template（租户隔离表）且 id
     * 来自 {@code POST /{id}/view} 路径参数、无前置装饰读取——强隔离开启时可直接误增
     * 跨租户模板的浏览计数。现条件自带租户口径，跨租户 id 命中 0 行、静默无副作用
     * （与「失败仅告警不阻塞」语义一致）。</p>
     */
    static Condition viewCountCondition(Long id) {
        return SqlWriters.withTenant(T, T.field("id", Long.class).eq(id));
    }

    /** 浏览计数 +1（乐观自增，失败仅告警不阻塞）。 */
    @Transactional
    public void incrementViewCount(Long id) {
        Field<Long> vc = T.field("view_count", Long.class);
        try {
            dsl.update(T.table())
                    .set(vc, vc.plus(1))
                    .where(viewCountCondition(id))
                    .execute();
        } catch (RuntimeException e) {
            log.warn("看板模板浏览计数更新失败 templateId={}", id, e);
        }
    }

    /** 按 id 查询（含逻辑删除过滤），不存在抛 404。 */
    @Transactional(readOnly = true)
    public DashboardTemplateView getById(Long id) {
        DashboardTemplate entity = SqlWriters.fetchById(dsl, T, DashboardTemplate.class, id);
        if (entity == null) {
            throw BusinessException.of(CommonErrorCode.NOT_FOUND, "看板模板不存在: " + id);
        }
        return toView(entity);
    }

    /** 删除模板（逻辑删除）。 */
    @Transactional
    public void delete(Long id) {
        requireExisting(id);
        SqlWriters.delete(dsl, T, id, true);
    }

    /** 分页查询（支持模板编码 / 名称关键字 / 状态筛选，逻辑删除自动排除）。 */
    @Transactional(readOnly = true)
    public PageResult<DashboardTemplateView> page(int page, int size, String templateCode,
                                                String templateName, String status,
                                                String sortField, String sortDirection) {
        List<Condition> conds = new ArrayList<>();
        conds.add(SqlWriters.notDeleted(T));
        if (templateCode != null && !templateCode.isBlank()) {
            conds.add(T.field("template_code", String.class).eq(templateCode.trim()));
        }
        if (templateName != null && !templateName.isBlank()) {
            conds.add(T.field("template_name", String.class)
                    .like("%" + SqlWriters.likePattern(templateName) + "%", '\\'));
        }
        if (status != null && !status.isBlank()) {
            conds.add(T.field("status", String.class).eq(status.trim()));
        }
        Condition cond = DSL.and(conds);
        PageQuery q = PageQuery.of(page, size, sortField, sortDirection);
        var raw = SqlWriters.page(dsl, T, DashboardTemplate.class, cond, q,
                SqlSorts.resolve(T, q, TEMPLATE_SORT_FIELDS,
                        T.field("created_at", LocalDateTime.class).desc(),
                        T.field("id", Long.class).desc()));
        List<DashboardTemplateView> views = raw.records().stream().map(this::toView).toList();
        return PageResult.of(raw.page(), raw.size(), raw.total(), views);
    }

    // ---------------- 内部辅助 ----------------

    private DashboardTemplate requireExisting(Long id) {
        DashboardTemplate entity = SqlWriters.fetchById(dsl, T, DashboardTemplate.class, id);
        if (entity == null) {
            throw BusinessException.of(CommonErrorCode.NOT_FOUND, "看板模板不存在: " + id);
        }
        return entity;
    }

    /** 状态白名单校验：create/update 的 status 入参须为 DRAFT/PUBLISHED/OFFLINE（null 表示不改动/缺省）。 */
    private static void validateStatus(String status) {
        if (status != null && !TEMPLATE_STATUSES.contains(status)) {
            throw BusinessException.badRequest(
                    "非法的模板状态: " + status + "（允许: DRAFT/PUBLISHED/OFFLINE）");
        }
    }

    /** 编码是否已被未删除模板占用（租户隔离口径，与唯一键 uk_dashboard_template_code_active 一致）。 */
    private boolean existsByCode(String templateCode) {
        return SqlWriters.count(dsl, T, DSL.and(
                SqlWriters.notDeleted(T),
                T.field("template_code", String.class).eq(templateCode))) > 0;
    }

    /** 编码是否被其他未删除模板占用（改码预校验，排除自身）。 */
    private boolean existsByCodeOther(String templateCode, Long selfId) {
        return SqlWriters.count(dsl, T, DSL.and(
                SqlWriters.notDeleted(T),
                T.field("template_code", String.class).eq(templateCode),
                T.field("id", Long.class).ne(selfId))) > 0;
    }

    /** 若传入 layout_json，则校验其为合法 JSON（语义交由前端约定，后端仅做语法校验）。 */
    private void validateLayoutJson(String layoutJson) {
        if (layoutJson == null || layoutJson.isBlank()) {
            return;
        }
        try {
            OBJECT_MAPPER.readTree(layoutJson);
        } catch (Exception e) {
            throw BusinessException.badRequest("layout_json 不是合法 JSON: " + e.getMessage());
        }
    }

    private DashboardTemplateView toView(DashboardTemplate e) {
        return new DashboardTemplateView(e.getId(), e.getTemplateCode(), e.getTemplateName(),
                e.getDescription(), e.getLayoutJson(), e.getStatus(), e.getViewCount(),
                e.getCreatedAt(), e.getUpdatedAt());
    }

    private String currentOperator() {
        return securityContextFacade.getCurrentPrincipal()
                .map(p -> {
                    CurrentPrincipal cp = p;
                    return cp.displayName() != null ? cp.displayName() : cp.username();
                })
                .orElse("system");
    }
}
