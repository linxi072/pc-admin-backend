package com.acme.scaffold.system.menu.service;
import com.acme.scaffold.common.context.SecurityContextFacade;

import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.common.tree.TreeBuilder;
import com.acme.scaffold.common.validation.RecordStatus;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.FetchSupport;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.system.menu.domain.model.SysMenu;
import com.acme.scaffold.system.menu.domain.rule.MenuTypeRules;
import com.acme.scaffold.system.menu.domain.CreateMenuRequest;
import com.acme.scaffold.system.menu.domain.MenuSortItem;
import com.acme.scaffold.system.menu.domain.MenuTreeView;
import com.acme.scaffold.system.menu.domain.UpdateMenuRequest;
import com.acme.scaffold.system.role.domain.model.SysRoleMenu;
import com.acme.scaffold.system.support.CurrentUserSupport;
import com.acme.scaffold.system.user.domain.model.SysUserRole;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 菜单服务：菜单树与维护。持久层由 MyBatis-Plus 迁移为 jOOQ。
 *
 * <p>缓存（M5 续）：{@link #tree()} 为管理端菜单树热点读（单一键），
 * {@link #menusForCurrentUser(Long)} 为每个登录用户的动态路由源（按用户键），
 * 均纳入 Spring Cache（TTL 由 {@code app.cache.ttl} 控制）。写路径
 * （增 / 删 / 改 / 排序）整缓存驱逐；角色菜单绑定（{@code RoleService}）与
 * 用户角色变更（{@code UserService}）按各自语义驱逐 {@value #USER_MENUS_CACHE}。
 */
@Service
@RequiredArgsConstructor
public class MenuService {

    private static final SqlTables.TableRef USER_ROLE = SqlTables.SYS_USER_ROLE;

    /** 管理端菜单树缓存名（单一 {@value #ALL_KEY} 键，监控页 / 清理端点按此定位）。 */
    public static final String MENU_TREE_CACHE = "menu-tree";

    /** 用户菜单树缓存名（键为用户 id，跨服务驱逐时引用此常量）。 */
    public static final String USER_MENUS_CACHE = "user-menus";

    /** {@value #MENU_TREE_CACHE} 的固定键（全站唯一一棵管理菜单树）。 */
    public static final String ALL_KEY = "ALL";

    private final DSLContext dsl;

    /** 新建菜单时写入 {@code created_by}；未认证上下文（内部调用）返回 null，列可空。 */
    private final SecurityContextFacade securityContextFacade;

    /** 桥接自代码生成层 {@code Tables.SYS_MENU} 的类型安全表引用（B15）。 */
    private static final SqlTables.TableRef MENU = SqlTables.SYS_MENU;

    /**
     * 返回菜单树（按 parentId 聚合排序）。
     *
     * <p>排序规则：同级内 {@code sort_no ASC, id ASC}。二级键 id 保证 sortNo 相同或未设置（默认 0）时
     * 顺序确定（按创建先后），避免同值情况下依赖数据库返回顺序导致列表展示不稳定。
     *
     * <p>缓存：管理端菜单管理页每次进入都会加载整树，属热点读；菜单写操作统一整缓存驱逐。
     */
    @Cacheable(cacheNames = MENU_TREE_CACHE, key = "'" + ALL_KEY + "'")
    public List<MenuTreeView> tree() {
        List<SysMenu> all = SqlWriters.fetchList(dsl, MENU, SysMenu.class,
                SqlWriters.notDeleted(MENU),
                SqlTables.SYS_MENU.field("sort_no", Integer.class).asc(),
                SqlTables.SYS_MENU.field("id", Long.class).asc());
        // 层级组装复用 common/tree/TreeBuilder（与 OrgService 同一实现，含环防护）
        return TreeBuilder.build(all, SysMenu::getId, MenuService::parentIdOf,
                m -> parentIdOf(m) == 0L, MenuService::toMenuTreeVO);
    }

    /** parentId 归一：null 视作顶级（0）。TreeBuilder 分组 / 顶层判定与 VO 映射共用。 */
    private static Long parentIdOf(SysMenu m) {
        return m.getParentId() == null ? 0L : m.getParentId();
    }

    private static MenuTreeView toMenuTreeVO(SysMenu m, List<MenuTreeView> children) {
        return new MenuTreeView(m.getId(), m.getParentId(), m.getMenuCode(), m.getMenuName(),
                m.getMenuType(), m.getRoutePath(), m.getComponentPath(), m.getPermissionCode(), m.getIcon(),
                m.getVisible(), m.getSortNo(), m.getStatus(), children);
    }

    /**
     * 返回当前登录用户「角色范围内」的菜单树（动态加载的核心）。
     *
     * <p>链路：用户 → 角色（sys_user_role）→ 菜单（sys_role_menu）→ 菜单树。
     * 仅纳入可见且启用的授权菜单，并补全其祖先链，保证前端渲染的树结构连通（子菜单不会悬空）。
     * 菜单数据完全源自角色配置，无任何前端硬编码，支持后续角色 / 权限的灵活调整。
     *
     * <p>缓存：登录 / 刷新 / 前端路由动态加载均走此方法，按用户 id 缓存；
     * 菜单写操作、角色菜单绑定变更、用户角色变更均会驱逐（见类注释）。
     * 菜单树仅驱动侧边栏展示，权限判定始终以 {@code sys_role_menu} 实时查询为准，
     * 缓存陈旧不影响授权安全（最坏多展示一个 TTL 周期的旧菜单）。
     */
    @Cacheable(cacheNames = USER_MENUS_CACHE, key = "#userId")
    public List<MenuTreeView> menusForCurrentUser(Long userId) {
        List<Long> roleIds = SqlWriters.fetchList(dsl, USER_ROLE, SysUserRole.class,
                        USER_ROLE.field("user_id", Long.class).eq(userId)).stream()
                .map(SysUserRole::getRoleId).distinct().toList();
        if (roleIds.isEmpty()) {
            return List.of();
        }
        Set<Long> authorizedMenuIds = SqlWriters.fetchList(dsl, SqlTables.SYS_ROLE_MENU, SysRoleMenu.class,
                        SqlTables.SYS_ROLE_MENU.field("role_id", Long.class).in(roleIds)).stream()
                .map(SysRoleMenu::getMenuId).collect(Collectors.toSet());
        if (authorizedMenuIds.isEmpty()) {
            return List.of();
        }
        List<SysMenu> all = SqlWriters.fetchList(dsl, MENU, SysMenu.class,
                SqlWriters.notDeleted(MENU));
        // 与 tree() 保持同一排序规则：sortNo ASC，二级键 id ASC 保证同值顺序确定
        all.sort(Comparator.comparingInt((SysMenu m) -> m.getSortNo() == null ? 0 : m.getSortNo())
                .thenComparing(SysMenu::getId));
        Map<Long, SysMenu> byId = all.stream()
                .collect(Collectors.toMap(SysMenu::getId, m -> m, (a, b) -> a));
        Set<Long> visibleIds = authorizedMenuIds.stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .filter(m -> m.getVisible() != null && m.getVisible() == 1)
                .filter(m -> "ACTIVE".equals(m.getStatus()))
                .map(SysMenu::getId)
                .collect(Collectors.toSet());
        // 补全祖先链，避免子菜单悬空导致渲染异常
        Set<Long> expanded = new HashSet<>(visibleIds);
        for (Long id : new ArrayList<>(visibleIds)) {
            SysMenu node = byId.get(id);
            Long pid = node != null ? node.getParentId() : 0L;
            while (pid != null && pid != 0L && byId.containsKey(pid) && expanded.add(pid)) {
                pid = byId.get(pid).getParentId();
            }
        }
        // expanded 为 HashSet，直接流式迭代会按其哈希序输出，令上方 all.sort 失效、
        // 侧边栏顺序与 sort_no 脱节；改从已排序的 all 过滤，输出与 tree() 同序
        // （sort_no ASC，二级键 id ASC），仅修正展示顺序，菜单集合不变。
        List<SysMenu> included = all.stream().filter(m -> expanded.contains(m.getId())).toList();
        // 层级组装复用 common/tree/TreeBuilder（与 tree() / OrgService 同一实现）
        return TreeBuilder.build(included, SysMenu::getId, MenuService::parentIdOf,
                m -> parentIdOf(m) == 0L, MenuService::toMenuTreeVO);
    }

    /**
     * 菜单类型写入前校验（若依对齐 P0-2）。
     *
     * <p>取值域与两套历史字面量的兼容理由见 {@code MenuTypeRules}：此处只拦截集合外的值，
     * 不做归一化，因此前端单字母与后端种子全名均原样落库，零行为变更。
     */
    private static String requireMenuType(String menuType) {
        if (!MenuTypeRules.isValid(menuType)) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                    "menuType 必须为 " + MenuTypeRules.allowedDescription());
        }
        return menuType;
    }

    /**
     * 菜单编码是否已被未删除菜单占用（显式全局口径：sys_menu 为平台表，租户豁免隔离，
     * 编码全站唯一，与唯一索引 uk_menu_code_active 一致；避免强隔离开启时被隐式收窄）。
     */
    private boolean existsByCode(String menuCode) {
        return SqlWriters.countGlobal(dsl, MENU,
                DSL.and(SqlWriters.notDeleted(MENU),
                        MENU.field("menu_code", String.class).eq(menuCode))) > 0;
    }

    /** 编码是否被其他未删除菜单占用（改码预校验，排除自身）。 */
    private boolean existsByCodeOther(String menuCode, Long selfId) {
        return SqlWriters.countGlobal(dsl, MENU,
                DSL.and(SqlWriters.notDeleted(MENU),
                        MENU.field("menu_code", String.class).eq(menuCode),
                        MENU.field("id", Long.class).ne(selfId))) > 0;
    }

    /** 创建菜单。写入前按全局口径查重 menu_code（sys_menu 为平台表，编码全站唯一）；
     * 写入后两个菜单缓存均整缓存驱逐（新菜单可能进入任意用户的可见集合）。 */
    @CacheEvict(cacheNames = {MENU_TREE_CACHE, USER_MENUS_CACHE}, allEntries = true)
    @Transactional
    public Long create(CreateMenuRequest request) {
        if (existsByCode(request.menuCode())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "菜单编码已存在: " + request.menuCode());
        }
        SysMenu menu = new SysMenu();
        menu.setParentId(request.parentId() == null ? 0L : request.parentId());
        menu.setMenuCode(request.menuCode());
        menu.setMenuName(request.menuName());
        menu.setMenuType(requireMenuType(request.menuType()));
        menu.setRoutePath(request.routePath());
        menu.setComponentPath(request.componentPath());
        menu.setPermissionCode(request.permissionCode());
        menu.setIcon(request.icon());
        menu.setVisible(request.visible() == null ? 1 : request.visible());
        menu.setSortNo(request.sortNo() == null ? 0 : request.sortNo());
        menu.setStatus(RecordStatus.normalize(request.status()));
        // V83 审计列：写入当前登录用户；未认证的内部调用保持 NULL，不阻断写入
        menu.setCreatedBy(CurrentUserSupport.currentUserId(securityContextFacade));
        try {
            SqlWriters.insert(dsl, MENU, menu);
        } catch (DataIntegrityViolationException e) {
            // 并发同编码创建：应用层查重与插入的时间窗由唯一键 uk_menu_code_active 兜底裁决，
            // 转换为与预校验一致的清晰 409。
            throw new BusinessException(CommonErrorCode.CONFLICT, "菜单编码已存在: " + request.menuCode());
        }
        return menu.getId();
    }

    /** 删除菜单（级联清理角色-菜单关联后整缓存驱逐）。 */
    @CacheEvict(cacheNames = {MENU_TREE_CACHE, USER_MENUS_CACHE}, allEntries = true)
    @Transactional
    public void delete(Long id) {
        long childCount = SqlWriters.count(dsl, MENU,
                DSL.and(SqlWriters.notDeleted(MENU),
                        SqlTables.SYS_MENU.field("parent_id", Long.class).eq(id)));
        if (childCount > 0) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "请先删除子菜单");
        }
        // 角色-菜单关联先清：该表无外键约束，漏删会残留孤儿行（菜单已删但角色仍"挂"着它，
        // 数据卫生失控且重建同 id 菜单时历史授权不会恢复）。与 RoleService.delete 的
        // 级联清理互为补充——那里按 role_id 清，这里按 menu_id 清。
        SqlWriters.deleteByColumn(dsl, SqlTables.SYS_ROLE_MENU, "menu_id", id);
        SqlWriters.delete(dsl, MENU, id, true);
    }

    /**
     * 更新菜单。可见性 / 状态 / 层级变更都会改变用户菜单树，故整缓存驱逐。
     * 改码时按全局口径查重（排除自身），并发时间窗由唯一键 uk_menu_code_active 兜底。
     */
    @CacheEvict(cacheNames = {MENU_TREE_CACHE, USER_MENUS_CACHE}, allEntries = true)
    @Transactional
    public void update(Long id, UpdateMenuRequest request) {
        SysMenu existing = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, MENU, SysMenu.class, id), "菜单不存在");
        Long newParentId = request.parentId() == null ? 0L : request.parentId();
        // 层级移动校验：parent_id 不变时跳过；变更时禁止挂到自身或其子孙之下（防环）
        if (!newParentId.equals(existing.getParentId())) {
            if (newParentId.equals(id)) {
                throw new BusinessException(CommonErrorCode.CONFLICT, "不能将菜单挂到自身之下");
            }
            if (newParentId != 0L) {
                SysMenu parent = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, MENU, SysMenu.class, newParentId), "父菜单不存在");
                List<SysMenu> all = SqlWriters.fetchList(dsl, MENU, SysMenu.class,
                        SqlWriters.notDeleted(MENU));
                if (collectDescendantIds(all, id).contains(newParentId)) {
                    throw new BusinessException(CommonErrorCode.CONFLICT, "不能将菜单移动到其子菜单之下");
                }
            }
        }
        boolean codeChanged = !request.menuCode().equals(existing.getMenuCode());
        if (codeChanged && existsByCodeOther(request.menuCode(), id)) {
            throw new BusinessException(CommonErrorCode.CONFLICT,
                    "菜单编码已存在: " + request.menuCode());
        }
        // version、tenant_id 维持原值（避免乐观锁重置 / 跨租户串改），其余字段按请求覆盖
        SysMenu menu = new SysMenu();
        menu.setParentId(newParentId);
        menu.setTenantId(existing.getTenantId());
        menu.setVersion(existing.getVersion());
        menu.setMenuCode(request.menuCode());
        menu.setMenuName(request.menuName());
        menu.setMenuType(requireMenuType(request.menuType()));
        menu.setRoutePath(request.routePath());
        menu.setComponentPath(request.componentPath());
        menu.setPermissionCode(request.permissionCode());
        menu.setIcon(request.icon());
        menu.setVisible(request.visible() == null ? existing.getVisible() : request.visible());
        menu.setSortNo(request.sortNo() == null ? existing.getSortNo() : request.sortNo());
        menu.setStatus(RecordStatus.mergeOrKeep(request.status(), existing.getStatus()));
        try {
            SqlWriters.updateById(dsl, MENU, id, menu);
        } catch (DataIntegrityViolationException e) {
            throw new BusinessException(CommonErrorCode.CONFLICT,
                    "菜单编码已存在: " + request.menuCode());
        }
    }

    /**
     * 批量调整菜单排序（拖拽排序 / 上移下移的持久化入口）。
     *
     * <p>仅更新 {@code sort_no} 一列：先按 id 取回现有行，复制其全部字段后仅覆盖 sortNo，
     * 避免 SysMenu 字段默认值（parentId=0、status=ACTIVE 等非 null 默认值）经 updateById
     * 的 NOT_NULL 策略误覆盖其他列（与 {@link #update} 同一范式）。任一菜单不存在即整体回滚。
     *
     * @param items 排序项列表（通常为同一父级下的全部子菜单，前端拖拽后按新顺序重算 sortNo）
     */
    /** 批量调整排序：排序直接影响两棵树的展示顺序，整缓存驱逐。 */
    @CacheEvict(cacheNames = {MENU_TREE_CACHE, USER_MENUS_CACHE}, allEntries = true)
    @Transactional
    public void reorder(List<MenuSortItem> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        for (MenuSortItem item : items) {
            SysMenu existing = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, MENU, SysMenu.class, item.id()), "菜单不存在: " + item.id());
            // 复制现有行，仅覆盖 sortNo（version/tenant_id 维持原值，与 update() 一致）
            SysMenu menu = new SysMenu();
            menu.setParentId(existing.getParentId());
            menu.setTenantId(existing.getTenantId());
            menu.setVersion(existing.getVersion());
            menu.setMenuCode(existing.getMenuCode());
            menu.setMenuName(existing.getMenuName());
            menu.setMenuType(existing.getMenuType());
            menu.setRoutePath(existing.getRoutePath());
            menu.setComponentPath(existing.getComponentPath());
            menu.setPermissionCode(existing.getPermissionCode());
            menu.setIcon(existing.getIcon());
            menu.setVisible(existing.getVisible());
            menu.setKeepAlive(existing.getKeepAlive());
            menu.setExternalUrl(existing.getExternalUrl());
            menu.setStatus(existing.getStatus());
            menu.setSortNo(item.sortNo());
            SqlWriters.updateById(dsl, MENU, item.id(), menu);
        }
    }

    /** 收集指定节点的全部子孙 id（含自身用于环路判断）。 */
    private Set<Long> collectDescendantIds(List<SysMenu> all, Long rootId) {
        Map<Long, List<SysMenu>> byParent = all.stream()
                .collect(Collectors.groupingBy(m -> m.getParentId() == null ? 0L : m.getParentId()));
        Set<Long> result = new HashSet<>();
        Deque<Long> stack = new ArrayDeque<>();
        stack.push(rootId);
        while (!stack.isEmpty()) {
            Long cur = stack.pop();
            for (SysMenu child : byParent.getOrDefault(cur, List.of())) {
                if (result.add(child.getId())) {
                    stack.push(child.getId());
                }
            }
        }
        return result;
    }
}
