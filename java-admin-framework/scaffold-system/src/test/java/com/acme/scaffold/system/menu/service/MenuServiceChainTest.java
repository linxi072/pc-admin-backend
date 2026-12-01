package com.acme.scaffold.system.menu.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.system.menu.domain.CreateMenuRequest;
import com.acme.scaffold.system.menu.domain.MenuSortItem;
import com.acme.scaffold.system.menu.domain.MenuTreeView;
import com.acme.scaffold.system.menu.domain.UpdateMenuRequest;
import com.acme.scaffold.system.menu.domain.model.SysMenu;
import com.acme.scaffold.system.role.domain.model.SysRoleMenu;
import com.acme.scaffold.system.user.domain.model.SysUserRole;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 菜单服务主链路回归：创建默认值与审计列、删除子菜单守卫与关联清理、
 * 更新防环校验与乐观锁/租户列保护、排序复制语义、用户动态菜单树
 * （可见性/状态过滤 + 祖先链补全 + 排序确定性）。
 */
class MenuServiceChainTest {

    private static MenuService service(Long currentUserId) {
        SecurityContextFacade security = mock(SecurityContextFacade.class);
        if (currentUserId == null) {
            when(security.getCurrentPrincipal()).thenReturn(Optional.empty());
        } else {
            when(security.getCurrentPrincipal()).thenReturn(Optional.of(new CurrentPrincipal(
                    currentUserId, "alice", "Alice", 7L, "admin-web", 1,
                    Set.of("USER"), Set.of())));
        }
        return new MenuService(mock(DSLContext.class), security);
    }

    private static SysMenu menu(Long id, Long parentId, String code, int sortNo,
                                Integer visible, String status) {
        SysMenu m = new SysMenu();
        m.setId(id);
        m.setParentId(parentId);
        m.setMenuCode(code);
        m.setMenuName("菜单" + id);
        m.setMenuType("MENU");
        m.setSortNo(sortNo);
        m.setVisible(visible);
        m.setStatus(status);
        m.setTenantId(7L);
        m.setVersion(3);
        return m;
    }

    @Test
    void createShouldApplyDefaultsAndAuditColumn() {
        MenuService menuService = service(42L);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), eq(SqlTables.SYS_MENU), any()))
                    .thenReturn(0L);

            menuService.create(new CreateMenuRequest(null, "system-demo", "演示菜单",
                    "MENU", "/demo", null, null, null, null, null, null));

            ArgumentCaptor<SysMenu> captor = ArgumentCaptor.forClass(SysMenu.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    captor.capture()));
            assertEquals(0L, captor.getValue().getParentId());
            assertEquals(1, captor.getValue().getVisible());
            assertEquals(0, captor.getValue().getSortNo());
            // V83 审计列：created_by 写入当前登录用户
            assertEquals(42L, captor.getValue().getCreatedBy());
        }
    }

    @Test
    void createShouldRejectUnknownMenuType() {
        MenuService menuService = service(null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            // 预校验顺序：编码查重先于类型校验，须先桩 countGlobal
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), eq(SqlTables.SYS_MENU), any()))
                    .thenReturn(0L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> menuService.create(new CreateMenuRequest(0L, "system-demo", "演示菜单",
                            "WIDGET", "/demo", null, null, null, 1, 0, "ACTIVE")));
            assertTrue(ex.getMessage().contains("menuType"));
        }
    }

    @Test
    void deleteWithChildrenShouldBeRejected() {
        MenuService menuService = service(null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.SYS_MENU), any()))
                    .thenReturn(1L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> menuService.delete(10L));
            assertEquals("请先删除子菜单", ex.getMessage());
            // 有子菜单时不得删除自身或清理角色关联
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(10L), eq(true)), never());
        }
    }

    @Test
    void deleteLeafShouldClearRoleMenuRelations() {
        MenuService menuService = service(null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.SYS_MENU), any()))
                    .thenReturn(0L);

            menuService.delete(10L);

            // 角色-菜单关联先清（无外键约束，漏删残留孤儿行），再软删菜单
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.SYS_ROLE_MENU), eq("menu_id"), eq(10L)));
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(10L), eq(true)));
        }
    }

    @Test
    void updateShouldRejectSelfParent() {
        MenuService menuService = service(null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), eq(10L))).thenReturn(menu(10L, 1L, "menu-a", 0, 1, "ACTIVE"));

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> menuService.update(10L, new UpdateMenuRequest(10L, "menu-a", "菜单10",
                            "MENU", null, null, null, null, 1, 0, null)));
            assertEquals("不能将菜单挂到自身之下", ex.getMessage());
        }
    }

    @Test
    void updateShouldRejectMoveUnderOwnDescendant() {
        MenuService menuService = service(null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), eq(10L))).thenReturn(menu(10L, 1L, "menu-a", 0, 1, "ACTIVE"));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), eq(20L))).thenReturn(menu(20L, 10L, "menu-b", 0, 1, "ACTIVE"));
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), any())).thenReturn(List.of(
                    menu(10L, 1L, "menu-a", 0, 1, "ACTIVE"),
                    menu(20L, 10L, "menu-b", 0, 1, "ACTIVE")));

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> menuService.update(10L, new UpdateMenuRequest(20L, "menu-a", "菜单10",
                            "MENU", null, null, null, null, 1, 0, null)));
            assertEquals("不能将菜单移动到其子菜单之下", ex.getMessage());
        }
    }

    @Test
    void updateShouldPreserveVersionAndTenantColumns() {
        MenuService menuService = service(null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), eq(10L))).thenReturn(menu(10L, 1L, "menu-a", 0, 1, "ACTIVE"));
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), eq(SqlTables.SYS_MENU), any()))
                    .thenReturn(0L);

            menuService.update(10L, new UpdateMenuRequest(1L, "menu-a2", "菜单10-改",
                    "MENU", null, null, null, null, null, null, null));

            ArgumentCaptor<SysMenu> captor = ArgumentCaptor.forClass(SysMenu.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(10L), captor.capture()));
            // version、tenant_id 维持原值（避免乐观锁重置 / 跨租户串改）
            assertEquals(3, captor.getValue().getVersion());
            assertEquals(7L, captor.getValue().getTenantId());
            // visible/sortNo 缺省保持原值
            assertEquals(1, captor.getValue().getVisible());
            assertEquals(0, captor.getValue().getSortNo());
        }
    }

    @Test
    void reorderShouldCopyRowAndChangeOnlySortNo() {
        MenuService menuService = service(null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), eq(10L))).thenReturn(menu(10L, 1L, "menu-a", 0, 1, "ACTIVE"));

            menuService.reorder(List.of(new MenuSortItem(10L, 5)));

            ArgumentCaptor<SysMenu> captor = ArgumentCaptor.forClass(SysMenu.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(10L), captor.capture()));
            assertEquals(5, captor.getValue().getSortNo());
            // 其余列复制原值，防 NOT_NULL 默认值误覆盖
            assertEquals(1L, captor.getValue().getParentId());
            assertEquals(3, captor.getValue().getVersion());
            assertEquals(7L, captor.getValue().getTenantId());
            assertEquals("menu-a", captor.getValue().getMenuCode());
        }
    }

    @Test
    void reorderMissingMenuShouldFailFast() {
        MenuService menuService = service(null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), eq(404L))).thenReturn(null);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> menuService.reorder(List.of(new MenuSortItem(404L, 1))));
            assertTrue(ex.getMessage().contains("404"));
        }
    }

    @Test
    void menusForCurrentUserShouldFilterVisibleAndActiveThenExpandAncestors() {
        MenuService menuService = service(null);

        SysUserRole userRole = new SysUserRole();
        userRole.setUserId(42L);
        userRole.setRoleId(1L);
        SysRoleMenu grant = new SysRoleMenu();
        grant.setRoleId(1L);
        grant.setMenuId(100L);

        // 100=已授权可见启用；200=已授权但不可见；300=已授权但停用；400=未授权；1=100 的父级
        List<SysMenu> allMenus = List.of(
                menu(1L, 0L, "system", 0, 1, "ACTIVE"),
                menu(100L, 1L, "user", 1, 1, "ACTIVE"),
                menu(200L, 1L, "hidden", 2, 0, "ACTIVE"),
                menu(300L, 1L, "disabled", 3, 1, "DISABLED"),
                menu(400L, 0L, "other", 4, 1, "ACTIVE"));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_USER_ROLE),
                    eq(SysUserRole.class), any())).thenReturn(List.of(userRole));
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_ROLE_MENU),
                    eq(SysRoleMenu.class), any())).thenReturn(List.of(grant));
            // 生产代码对返回列表原地 sort，须为可变列表
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), any())).thenReturn(new java.util.ArrayList<>(allMenus));

            List<MenuTreeView> tree = menuService.menusForCurrentUser(42L);

            // 仅根节点 1 入树（100 已授权可见，其祖先 1 自动补全；200/300/400 排除）
            assertEquals(1, tree.size());
            assertEquals(1L, tree.get(0).id());
            assertEquals(1, tree.get(0).children().size());
            assertEquals(100L, tree.get(0).children().get(0).id());
        }
    }

    @Test
    void menusForCurrentUserWithoutRolesShouldReturnEmpty() {
        MenuService menuService = service(null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_USER_ROLE),
                    eq(SysUserRole.class), any())).thenReturn(List.of());

            assertTrue(menuService.menusForCurrentUser(42L).isEmpty());
        }
    }
}
