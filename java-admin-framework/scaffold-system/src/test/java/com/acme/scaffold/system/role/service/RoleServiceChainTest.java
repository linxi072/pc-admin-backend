package com.acme.scaffold.system.role.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.security.token.service.TokenVersionService;
import com.acme.scaffold.system.role.domain.CreateRoleRequest;
import com.acme.scaffold.system.role.domain.model.SysRole;
import com.acme.scaffold.system.role.domain.model.SysRoleApi;
import com.acme.scaffold.system.role.domain.model.SysRoleDataScope;
import com.acme.scaffold.system.role.domain.model.SysRoleMenu;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * 角色服务主链路回归：创建默认值与菜单/接口绑定、更新绑定二义契约
 * （null=不改动 / 空集合=清空）与令牌失效联动、删除级联清理顺序。
 */
class RoleServiceChainTest {

    private static RoleService service() {
        return new RoleService(mock(DSLContext.class), mock(TokenVersionService.class));
    }

    /** 深桩 DSLContext：delete→where→execute 链自动返回默认值。 */
    private static DSLContext deepStubDsl() {
        return mock(DSLContext.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    }

    private static SysRole existingRole(Long id) {
        SysRole role = new SysRole();
        role.setId(id);
        role.setRoleCode("FINANCE");
        role.setRoleName("财务角色");
        role.setRoleType("BUSINESS");
        role.setStatus("ACTIVE");
        role.setSortNo(0);
        return role;
    }

    @Test
    void createShouldApplyDefaultsAndBindMenusAndApis() {
        TokenVersionService tokenVersionService = mock(TokenVersionService.class);
        RoleService roleService = new RoleService(mock(DSLContext.class), tokenVersionService);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), eq(SqlTables.SYS_ROLE), any()))
                    .thenReturn(0L);
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_ROLE), any(SysRole.class)))
                    .thenAnswer(inv -> {
                        SysRole r = inv.getArgument(2);
                        r.setId(99L);
                        return null;
                    });

            roleService.create(new CreateRoleRequest("FINANCE", "财务角色", null, "active",
                    null, Set.of(10L, 11L), Set.of(20L)));

            ArgumentCaptor<SysRole> roleCaptor = ArgumentCaptor.forClass(SysRole.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_ROLE),
                    roleCaptor.capture()));
            // 缺省语义：roleType 回落 BUSINESS、status 归一大写、sortNo 回落 0
            assertEquals("BUSINESS", roleCaptor.getValue().getRoleType());
            assertEquals("ACTIVE", roleCaptor.getValue().getStatus());
            assertEquals(0, roleCaptor.getValue().getSortNo());

            // 菜单/接口逐条绑定到新角色
            ArgumentCaptor<SysRoleMenu> menuCaptor = ArgumentCaptor.forClass(SysRoleMenu.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_ROLE_MENU),
                    menuCaptor.capture()), org.mockito.Mockito.times(2));
            assertEquals(Set.of(10L, 11L),
                    menuCaptor.getAllValues().stream().map(SysRoleMenu::getMenuId)
                            .collect(java.util.stream.Collectors.toSet()));
            assertEquals(99L, menuCaptor.getValue().getRoleId());

            ArgumentCaptor<SysRoleApi> apiCaptor = ArgumentCaptor.forClass(SysRoleApi.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_ROLE_API),
                    apiCaptor.capture()));
            assertEquals(20L, apiCaptor.getValue().getApiId());
            assertEquals(99L, apiCaptor.getValue().getRoleId());
            verify(tokenVersionService, never()).bumpRoleHolders(any());
        }
    }

    @Test
    void createDuplicateCodeShouldReturnConflict() {
        RoleService roleService = service();

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), eq(SqlTables.SYS_ROLE), any()))
                    .thenReturn(1L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> roleService.create(new CreateRoleRequest("FINANCE", "财务角色",
                            "BUSINESS", "ACTIVE", 0, Set.of(), Set.of())));
            assertEquals("角色编码已存在", ex.getMessage());
        }
    }

    @Test
    void createRaceConflictShouldMapToSame409Message() {
        RoleService roleService = service();

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), eq(SqlTables.SYS_ROLE), any()))
                    .thenReturn(0L);
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_ROLE), any(SysRole.class)))
                    .thenThrow(new DataIntegrityViolationException("duplicate key"));

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> roleService.create(new CreateRoleRequest("FINANCE", "财务角色",
                            "BUSINESS", "ACTIVE", 0, Set.of(), Set.of())));
            assertEquals("角色编码已存在", ex.getMessage());
        }
    }

    @Test
    void updateWithNullBindingsShouldKeepGrantsAndNotBumpToken() {
        TokenVersionService tokenVersionService = mock(TokenVersionService.class);
        RoleService roleService = new RoleService(mock(DSLContext.class), tokenVersionService);
        CreateRoleRequest request = new CreateRoleRequest("FINANCE", "财务角色-新名",
                null, null, null, null, null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_ROLE),
                    eq(SysRole.class), eq(5L))).thenReturn(existingRole(5L));

            roleService.update(5L, request);

            // menuIds/apiIds 为 null = 本次不改动绑定：不重建、不触发令牌失效
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.SYS_ROLE_MENU), eq("role_id"), eq(5L)), never());
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.SYS_ROLE_API), eq("role_id"), eq(5L)), never());
            verify(tokenVersionService, never()).bumpRoleHolders(any());
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.SYS_ROLE),
                    eq(5L), any(SysRole.class)));
        }
    }

    @Test
    void updateWithEmptyBindingSetShouldClearGrantsAndBumpRoleHolders() {
        TokenVersionService tokenVersionService = mock(TokenVersionService.class);
        RoleService roleService = new RoleService(mock(DSLContext.class), tokenVersionService);
        CreateRoleRequest request = new CreateRoleRequest("FINANCE", "财务角色-新名",
                null, null, null, Set.of(), null);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_ROLE),
                    eq(SysRole.class), eq(5L))).thenReturn(existingRole(5L));

            roleService.update(5L, request);

            // 空集合 = 清空全部绑定：删除关联（无新插入），且菜单授权变化触发令牌失效
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.SYS_ROLE_MENU), eq("role_id"), eq(5L)));
            verify(tokenVersionService).bumpRoleHolders(List.of(5L));
        }
    }

    @Test
    void updateMissingRoleShouldFailFast() {
        RoleService roleService = service();

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_ROLE),
                    eq(SysRole.class), eq(404L))).thenReturn(null);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> roleService.update(404L, new CreateRoleRequest("X", "x",
                            null, null, null, null, null)));
            assertEquals("角色不存在", ex.getMessage());
        }
    }

    @Test
    void deleteShouldCascadeAllRelationsAndBumpHolders() {
        DSLContext dsl = deepStubDsl();
        TokenVersionService tokenVersionService = mock(TokenVersionService.class);
        RoleService roleService = new RoleService(dsl, tokenVersionService);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            // 无 CUSTOM 数据权限规则：不应触发机构关联清理
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_ROLE_DATA_SCOPE),
                    eq(SysRoleDataScope.class), any())).thenReturn(List.of());

            roleService.delete(5L);

            verify(tokenVersionService).bumpRoleHolders(List.of(5L));
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.SYS_USER_ROLE), eq("role_id"), eq(5L)));
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.SYS_ROLE),
                    eq(5L), eq(true)));
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.SYS_ROLE_MENU), eq("role_id"), eq(5L)));
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.SYS_ROLE_API), eq("role_id"), eq(5L)));
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.SYS_ROLE_DATA_SCOPE), eq("role_id"), eq(5L)));
            verify(dsl, never()).delete(any());
        }
    }

    @Test
    void deleteWithCustomDataScopeShouldClearOrgRelationsFirst() {
        DSLContext dsl = deepStubDsl();
        RoleService roleService = new RoleService(dsl, mock(TokenVersionService.class));

        SysRoleDataScope rule = new SysRoleDataScope();
        rule.setId(77L);
        rule.setRoleId(5L);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_ROLE_DATA_SCOPE),
                    eq(SysRoleDataScope.class), any())).thenReturn(List.of(rule));

            roleService.delete(5L);

            // CUSTOM 规则存在：先清机构关联（按 rule_id），再清规则行
            verify(dsl).delete(SqlTables.SYS_ROLE_DATA_SCOPE_ORG.table());
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.SYS_ROLE_DATA_SCOPE), eq("role_id"), eq(5L)));
        }
    }
}
