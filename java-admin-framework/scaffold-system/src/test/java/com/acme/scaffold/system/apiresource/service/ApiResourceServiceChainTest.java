package com.acme.scaffold.system.apiresource.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.system.apiresource.domain.ApiResourceScanResult;
import com.acme.scaffold.system.apiresource.domain.CreateApiResourceRequest;
import com.acme.scaffold.system.apiresource.domain.ScannedApiResource;
import com.acme.scaffold.system.apiresource.domain.UpdateApiResourceRequest;
import com.acme.scaffold.system.apiresource.domain.model.SysApiResource;
import com.acme.scaffold.system.role.domain.model.SysRole;
import com.acme.scaffold.system.role.domain.model.SysRoleApi;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 接口资源服务主链路回归：手工 CRUD 默认值与物理删除语义、扫描预览差异分类
 * （新增/更新/失效/无变化、免鉴权与无权限码接口不落库）、同步写库契约
 * （仅同步三字段、人工 status/riskLevel 不被覆盖、新增自动授予 SUPER_ADMIN 且幂等）。
 */
class ApiResourceServiceChainTest {

    private static ApiResourceService service(ApiResourceScanner scanner) {
        return new ApiResourceService(mock(DSLContext.class), scanner);
    }

    private static ScannedApiResource scanned(String method, String path, String code,
                                              String authMode, boolean hasPermission) {
        return new ScannedApiResource(method, path, code, "资源" + path, "Ctrl#m",
                authMode, hasPermission);
    }

    private static SysApiResource row(Long id, String method, String path, String code) {
        SysApiResource r = new SysApiResource();
        r.setId(id);
        r.setHttpMethod(method);
        r.setPathPattern(path);
        r.setPermissionCode(code);
        // 与 scanned() 的命名规则一致，避免 isOutdated 因 resourceName 误判为 changed
        r.setResourceName("资源" + path);
        r.setAuthMode(ScannedApiResource.AUTH_REQUIRED);
        r.setStatus("ACTIVE");
        r.setRiskLevel("HIGH");
        return r;
    }

    @Test
    void createShouldNormalizeMethodAndApplyDefaults() {
        ApiResourceService apiResourceService = service(mock(ApiResourceScanner.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            apiResourceService.create(new CreateApiResourceRequest("用户查询", "system:user:list",
                    "get", "/api/system/users", null, null));

            ArgumentCaptor<SysApiResource> captor = ArgumentCaptor.forClass(SysApiResource.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    captor.capture()));
            assertEquals("GET", captor.getValue().getHttpMethod());
            assertEquals("REQUIRED", captor.getValue().getAuthMode());
            assertEquals("NORMAL", captor.getValue().getRiskLevel());
        }
    }

    @Test
    void deleteMissingResourceShouldFailFast() {
        ApiResourceService apiResourceService = service(mock(ApiResourceScanner.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    eq(SysApiResource.class), eq(404L))).thenReturn(null);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> apiResourceService.delete(404L));
            assertEquals("接口资源不存在", ex.getMessage());
        }
    }

    @Test
    void deleteShouldBePhysicalNotLogical() {
        ApiResourceService apiResourceService = service(mock(ApiResourceScanner.class));

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    eq(SysApiResource.class), eq(7L))).thenReturn(row(7L, "GET", "/x", "x:read"));

            apiResourceService.delete(7L);

            // sys_api_resource 无 deleted 列：物理删除（logical=false），不产生软删标记
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    eq(7L), eq(false)));
        }
    }

    @Test
    void scanPreviewShouldClassifyAndSkipNonAuthorizable() {
        ApiResourceScanner scanner = mock(ApiResourceScanner.class);
        when(scanner.scan()).thenReturn(List.of(
                scanned("GET", "/new", "new:read", ScannedApiResource.AUTH_REQUIRED, true),
                scanned("GET", "/b", "b:read-v2", ScannedApiResource.AUTH_REQUIRED, true),
                scanned("GET", "/a", "a:read", ScannedApiResource.AUTH_REQUIRED, true),
                scanned("POST", "/login", ScannedApiResource.NO_PERMISSION,
                        ScannedApiResource.AUTH_ANONYMOUS, false),
                scanned("GET", "/profile", ScannedApiResource.NO_PERMISSION,
                        ScannedApiResource.AUTH_REQUIRED, false)));
        when(scanner.shouldPersist(any())).thenCallRealMethod();
        ApiResourceService apiResourceService = service(scanner);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    eq(SysApiResource.class), any())).thenReturn(List.of(
                    row(1L, "GET", "/a", "a:read"),
                    row(2L, "GET", "/b", "b:read-old"),
                    row(3L, "DELETE", "/gone", "gone:delete")));

            ApiResourceScanResult preview = apiResourceService.scanPreview();

            assertEquals(1, preview.newResources().size());
            assertEquals("GET /new", preview.newResources().get(0).uniqueKey());
            assertEquals(1, preview.changedResources().size());
            assertEquals("GET /b", preview.changedResources().get(0).uniqueKey());
            // 免鉴权 / 无权限码接口不参与比对，库里失效记录仅报告不删除
            assertEquals(1, preview.orphanedResources().size());
            assertEquals(3L, preview.orphanedResources().get(0).id());
            assertEquals(1L, preview.unchangedCount());
            assertEquals(5, preview.total());
        }
    }

    @Test
    void syncShouldInsertNewGrantSuperAdminAndKeepManualFieldsOnUpdate() {
        ApiResourceScanner scanner = mock(ApiResourceScanner.class);
        when(scanner.scan()).thenReturn(List.of(
                scanned("GET", "/new", "new:read", ScannedApiResource.AUTH_REQUIRED, true),
                scanned("GET", "/b", "b:read-v2", ScannedApiResource.AUTH_REQUIRED, true)));
        when(scanner.shouldPersist(any())).thenCallRealMethod();
        ApiResourceService apiResourceService = service(scanner);

        SysRole superAdmin = new SysRole();
        superAdmin.setId(9L);
        superAdmin.setRoleCode("SUPER_ADMIN");

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    eq(SysApiResource.class), any())).thenReturn(List.of(
                    row(2L, "GET", "/b", "b:read-old")));
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    any(SysApiResource.class))).thenAnswer(inv -> {
                SysApiResource r = inv.getArgument(2);
                r.setId(77L);
                return null;
            });
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.SYS_ROLE),
                    eq(SysRole.class), any())).thenReturn(superAdmin);
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.SYS_ROLE_API), any()))
                    .thenReturn(0L);

            var result = apiResourceService.sync();

            assertEquals(1L, result.insertedCount());
            assertEquals(1L, result.updatedCount());

            // 新增行：controller_method 落库，且自动授予 SUPER_ADMIN（本次新插入才授予）
            ArgumentCaptor<SysApiResource> insertCaptor = ArgumentCaptor.forClass(SysApiResource.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    insertCaptor.capture()));
            assertEquals("GET /new", insertCaptor.getValue().getHttpMethod() + " "
                    + insertCaptor.getValue().getPathPattern());
            ArgumentCaptor<SysRoleApi> grantCaptor = ArgumentCaptor.forClass(SysRoleApi.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_ROLE_API),
                    grantCaptor.capture()));
            assertEquals(9L, grantCaptor.getValue().getRoleId());
            assertEquals(77L, grantCaptor.getValue().getApiId());

            // 更新行：仅同步 resourceName/permissionCode/authMode（及 method/path），
            // status/riskLevel 必须显式置 null（NOT_NULL 更新策略下跳过），人工值不被覆盖
            ArgumentCaptor<SysApiResource> updateCaptor = ArgumentCaptor.forClass(SysApiResource.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    eq(2L), updateCaptor.capture()));
            assertEquals("b:read-v2", updateCaptor.getValue().getPermissionCode());
            assertNull(updateCaptor.getValue().getStatus());
            assertNull(updateCaptor.getValue().getRiskLevel());
        }
    }

    @Test
    void syncShouldNotReGrantWhenBindingExists() {
        ApiResourceScanner scanner = mock(ApiResourceScanner.class);
        when(scanner.scan()).thenReturn(List.of(
                scanned("GET", "/new", "new:read", ScannedApiResource.AUTH_REQUIRED, true)));
        when(scanner.shouldPersist(any())).thenCallRealMethod();
        ApiResourceService apiResourceService = service(scanner);

        SysRole superAdmin = new SysRole();
        superAdmin.setId(9L);
        superAdmin.setRoleCode("SUPER_ADMIN");

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    eq(SysApiResource.class), any())).thenReturn(List.of());
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    any(SysApiResource.class))).thenAnswer(inv -> {
                SysApiResource r = inv.getArgument(2);
                r.setId(77L);
                return null;
            });
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.SYS_ROLE),
                    eq(SysRole.class), any())).thenReturn(superAdmin);
            // 已存在绑定：不重复插入（幂等），人工收回的授权也不会被重新插入
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.SYS_ROLE_API), any()))
                    .thenReturn(1L);

            apiResourceService.sync();

            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_ROLE_API),
                    any(SysRoleApi.class)), never());
        }
    }

    @Test
    void syncWithoutSuperAdminRoleShouldSkipGrantSilently() {
        ApiResourceScanner scanner = mock(ApiResourceScanner.class);
        when(scanner.scan()).thenReturn(List.of(
                scanned("GET", "/new", "new:read", ScannedApiResource.AUTH_REQUIRED, true)));
        when(scanner.shouldPersist(any())).thenCallRealMethod();
        ApiResourceService apiResourceService = service(scanner);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    eq(SysApiResource.class), any())).thenReturn(List.of());
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    any(SysApiResource.class))).thenAnswer(inv -> {
                SysApiResource r = inv.getArgument(2);
                r.setId(77L);
                return null;
            });
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.SYS_ROLE),
                    eq(SysRole.class), any())).thenReturn(null);

            var result = apiResourceService.sync();

            assertEquals(1L, result.insertedCount());
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_ROLE_API),
                    any(SysRoleApi.class)), never());
            // 失效记录（孤儿）在同步路径中也不删除
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.SYS_API_RESOURCE),
                    any(), eq(false)), never());
        }
    }
}
