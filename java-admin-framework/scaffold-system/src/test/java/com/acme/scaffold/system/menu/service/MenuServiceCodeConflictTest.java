package com.acme.scaffold.system.menu.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.system.menu.domain.CreateMenuRequest;
import com.acme.scaffold.system.menu.domain.UpdateMenuRequest;
import com.acme.scaffold.system.menu.domain.model.SysMenu;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.dao.DataIntegrityViolationException;

/** 菜单编码唯一键并发兜底回归：数据库冲突须转成与预校验一致的业务 409，正常路径不受影响。 */
class MenuServiceCodeConflictTest {

    private static MenuService service() {
        SecurityContextFacade security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.empty());
        return new MenuService(mock(DSLContext.class), security);
    }

    private static CreateMenuRequest createRequest() {
        return new CreateMenuRequest(0L, "system-demo", "演示菜单", "MENU",
                "/demo", null, null, null, 1, 0, "ACTIVE");
    }

    private static UpdateMenuRequest updateRequest(String code) {
        return new UpdateMenuRequest(0L, code, "演示菜单", "MENU",
                "/demo", null, null, null, null, null, null);
    }

    private static SysMenu existing(Long id, String code) {
        SysMenu menu = new SysMenu();
        menu.setId(id);
        menu.setParentId(0L);
        menu.setMenuCode(code);
        menu.setMenuName("既有菜单");
        menu.setMenuType("MENU");
        return menu;
    }

    @Test
    void createWithDuplicateCodeShouldConflict() {
        MenuService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), any(), any())).thenReturn(1L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(createRequest()));

            assertTrue(ex.getMessage().contains("菜单编码已存在: system-demo"), ex.getMessage());
            // 预校验命中后不得再走插入
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), any(), any()), never());
        }
    }

    @Test
    void createShouldMapUniqueKeyViolationToConflict() {
        MenuService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), any(), any())).thenReturn(0L);
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), any(), any()))
                    .thenThrow(new DataIntegrityViolationException("duplicate key"));

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(createRequest()));

            assertTrue(ex.getMessage().contains("菜单编码已存在: system-demo"),
                    "并发查重与插入的时间窗由唯一键兜底，须转 409");
        }
    }

    @Test
    void createWithUniqueCodeShouldPass() {
        MenuService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), any(), any())).thenReturn(0L);

            assertDoesNotThrow(() -> service.create(createRequest()));
        }
    }

    @Test
    void updateWithCodeTakenByOtherShouldConflict() {
        MenuService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), eq(1L))).thenReturn(existing(1L, "old-code"));
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), any(), any())).thenReturn(1L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.update(1L, updateRequest("new-code")));

            assertTrue(ex.getMessage().contains("菜单编码已存在: new-code"), ex.getMessage());
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), any(), any(), any()),
                    never());
        }
    }

    @Test
    void updateWithUnchangedCodeShouldSkipPrecheck() {
        MenuService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), eq(1L))).thenReturn(existing(1L, "old-code"));
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), any(), any())).thenReturn(1L);

            assertDoesNotThrow(() -> service.update(1L, updateRequest("old-code")),
                    "编码未改动时无须查重");
            writers.verify(() -> SqlWriters.countGlobal(any(DSLContext.class), any(), any()), never());
        }
    }

    @Test
    void updateShouldMapUniqueKeyViolationToConflict() {
        MenuService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.SYS_MENU),
                    eq(SysMenu.class), eq(1L))).thenReturn(existing(1L, "old-code"));
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), any(), any())).thenReturn(0L);
            writers.when(() -> SqlWriters.updateById(any(DSLContext.class), any(), any(), any()))
                    .thenThrow(new DataIntegrityViolationException("duplicate key"));

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.update(1L, updateRequest("new-code")));

            assertTrue(ex.getMessage().contains("菜单编码已存在: new-code"), ex.getMessage());
        }
    }

    @Test
    void conflictShouldCarry409ErrorCode() {
        MenuService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.countGlobal(any(DSLContext.class), any(), any())).thenReturn(1L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(createRequest()));

            assertSame(CommonErrorCode.CONFLICT, ex.getErrorCode(), "编码冲突必须以 409 错误码返回");
        }
    }
}
