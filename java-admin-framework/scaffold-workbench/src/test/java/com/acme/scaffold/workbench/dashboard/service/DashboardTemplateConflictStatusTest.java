package com.acme.scaffold.workbench.dashboard.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
import com.acme.scaffold.workbench.dashboard.domain.TemplateSaveRequest;
import com.acme.scaffold.workbench.dashboard.domain.TemplateUpdateRequest;
import com.acme.scaffold.workbench.dashboard.domain.model.DashboardTemplate;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * 看板模板编码唯一键并发兜底与状态白名单回归：数据库冲突须转成与预校验一致的业务 409；
 * 任意状态字符串不得绕过 DRAFT/PUBLISHED/OFFLINE 状态机；正常路径不受影响。
 */
class DashboardTemplateConflictStatusTest {

    private static DashboardTemplateService service() {
        SecurityContextFacade security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.empty());
        return new DashboardTemplateService(mock(DSLContext.class), security);
    }

    private static TemplateSaveRequest saveRequest() {
        TemplateSaveRequest req = new TemplateSaveRequest();
        req.setTemplateCode("SALES-BOARD");
        req.setTemplateName("销售看板");
        req.setLayoutJson("{\"cards\":[]}");
        return req;
    }

    private static DashboardTemplate existing(Long id, String code) {
        DashboardTemplate entity = new DashboardTemplate();
        entity.setId(id);
        entity.setTemplateCode(code);
        entity.setTemplateName("既有模板");
        entity.setStatus("DRAFT");
        return entity;
    }

    @Test
    void createWithDuplicateCodeShouldConflict() {
        DashboardTemplateService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.count(any(DSLContext.class), any(), any())).thenReturn(1L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(saveRequest()));

            assertTrue(ex.getMessage().contains("看板模板编码已存在: SALES-BOARD"), ex.getMessage());
            // 预校验命中后不得再走插入
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), any(), any()), never());
        }
    }

    @Test
    void createShouldMapUniqueKeyViolationToConflict() {
        DashboardTemplateService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.count(any(DSLContext.class), any(), any())).thenReturn(0L);
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), any(), any()))
                    .thenThrow(new DataIntegrityViolationException("duplicate key"));

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(saveRequest()));

            assertTrue(ex.getMessage().contains("看板模板编码已存在: SALES-BOARD"),
                    "并发查重与插入的时间窗由唯一键兜底，须转 409");
        }
    }

    @Test
    void createWithUniqueCodeShouldPass() {
        DashboardTemplateService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.count(any(DSLContext.class), any(), any())).thenReturn(0L);

            assertDoesNotThrow(() -> service.create(saveRequest()));
        }
    }

    @Test
    void createShouldAcceptWhitelistedStatusExplicitly() {
        DashboardTemplateService service = service();
        TemplateSaveRequest req = saveRequest();
        req.setStatus("PUBLISHED");
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.count(any(DSLContext.class), any(), any())).thenReturn(0L);

            assertDoesNotThrow(() -> service.create(req), "白名单内状态允许显式指定");
        }
    }

    @Test
    void createShouldRejectIllegalStatus() {
        DashboardTemplateService service = service();
        TemplateSaveRequest req = saveRequest();
        req.setStatus("GARBAGE");
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.create(req));

            assertTrue(ex.getMessage().contains("非法的模板状态: GARBAGE"), ex.getMessage());
            // 状态校验先于查重，非法状态不得触发查重查询
            writers.verify(() -> SqlWriters.count(any(DSLContext.class), any(), any()), never());
        }
    }

    @Test
    void updateWithCodeTakenByOtherShouldConflict() {
        DashboardTemplateService service = service();
        TemplateUpdateRequest req = new TemplateUpdateRequest();
        req.setId(1L);
        req.setTemplateCode("OTHER-CODE");
        req.setTemplateName("改名");
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.DASHBOARD_TEMPLATE),
                    eq(DashboardTemplate.class), eq(1L))).thenReturn(existing(1L, "SALES-BOARD"));
            writers.when(() -> SqlWriters.count(any(DSLContext.class), any(), any())).thenReturn(1L);

            BusinessException ex = assertThrows(BusinessException.class, () -> service.update(req));

            assertTrue(ex.getMessage().contains("看板模板编码已存在: OTHER-CODE"), ex.getMessage());
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), any(), any(), any()),
                    never());
        }
    }

    @Test
    void updateWithUnchangedCodeShouldSkipPrecheck() {
        DashboardTemplateService service = service();
        TemplateUpdateRequest req = new TemplateUpdateRequest();
        req.setId(1L);
        req.setTemplateCode("SALES-BOARD");
        req.setTemplateName("改名");
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.DASHBOARD_TEMPLATE),
                    eq(DashboardTemplate.class), eq(1L))).thenReturn(existing(1L, "SALES-BOARD"));
            writers.when(() -> SqlWriters.count(any(DSLContext.class), any(), any())).thenReturn(1L);

            assertDoesNotThrow(() -> service.update(req), "编码未改动时无须查重");
            writers.verify(() -> SqlWriters.count(any(DSLContext.class), any(), any()), never());
        }
    }

    @Test
    void updateShouldMapUniqueKeyViolationToConflict() {
        DashboardTemplateService service = service();
        TemplateUpdateRequest req = new TemplateUpdateRequest();
        req.setId(1L);
        req.setTemplateCode("OTHER-CODE");
        req.setTemplateName("改名");
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.DASHBOARD_TEMPLATE),
                    eq(DashboardTemplate.class), eq(1L))).thenReturn(existing(1L, "SALES-BOARD"));
            writers.when(() -> SqlWriters.count(any(DSLContext.class), any(), any())).thenReturn(0L);
            writers.when(() -> SqlWriters.updateById(any(DSLContext.class), any(), any(), any()))
                    .thenThrow(new DataIntegrityViolationException("duplicate key"));

            BusinessException ex = assertThrows(BusinessException.class, () -> service.update(req));

            assertTrue(ex.getMessage().contains("看板模板编码已存在: OTHER-CODE"), ex.getMessage());
        }
    }

    @Test
    void updateShouldRejectIllegalStatus() {
        DashboardTemplateService service = service();
        TemplateUpdateRequest req = new TemplateUpdateRequest();
        req.setId(1L);
        req.setTemplateCode("SALES-BOARD");
        req.setTemplateName("改名");
        req.setStatus("DRAFT ");
        // 白名单为精确匹配：带空白/大小写变体一律拒绝，避免静默归一化造成状态漂移
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.DASHBOARD_TEMPLATE),
                    eq(DashboardTemplate.class), eq(1L))).thenReturn(existing(1L, "SALES-BOARD"));
            BusinessException ex = assertThrows(BusinessException.class, () -> service.update(req));

            assertTrue(ex.getMessage().contains("非法的模板状态"), ex.getMessage());
        }
    }

    @Test
    void conflictShouldCarry409ErrorCode() {
        DashboardTemplateService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.count(any(DSLContext.class), any(), any())).thenReturn(1L);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(saveRequest()));

            assertSame(CommonErrorCode.CONFLICT, ex.getErrorCode(), "编码冲突必须以 409 错误码返回");
        }
    }
}
