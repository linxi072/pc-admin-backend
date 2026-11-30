package com.acme.scaffold.cms.category.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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

import com.acme.scaffold.cms.category.domain.CategoryCreateRequest;
import com.acme.scaffold.cms.category.domain.CategoryUpdateRequest;
import com.acme.scaffold.cms.category.domain.model.CmsCategory;
import com.acme.scaffold.cms.category.domain.rule.CmsCategoryRules;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** 栏目状态白名单回归：任意状态字符串不得绕过 ACTIVE/DISABLED 落库，缺省与规范化语义不变。 */
class CmsCategoryServiceStatusValidationTest {

    private static CmsCategoryService service() {
        SecurityContextFacade security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.empty());
        return new CmsCategoryService(mock(DSLContext.class), security);
    }

    private static CategoryCreateRequest createRequest(String status) {
        CategoryCreateRequest req = new CategoryCreateRequest();
        req.setCategoryCode("news");
        req.setCategoryName("新闻栏目");
        req.setStatus(status);
        return req;
    }

    private static CategoryUpdateRequest updateRequest(String status) {
        CategoryUpdateRequest req = new CategoryUpdateRequest();
        req.setId(1L);
        req.setCategoryCode("news");
        req.setCategoryName("新闻栏目");
        req.setStatus(status);
        return req;
    }

    @Test
    void createShouldRejectIllegalStatus() {
        CmsCategoryService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), any(), any(), any()))
                    .thenReturn(null);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.create(createRequest("GARBAGE")));

            assertTrue(ex.getMessage().contains("栏目状态仅支持 ACTIVE / DISABLED"), ex.getMessage());
            // 状态校验先于插入，垃圾状态不得落库
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), any(), any()),
                    never());
        }
    }

    @Test
    void updateShouldRejectIllegalStatus() {
        CmsCategoryService service = service();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), any(), any(), any()))
                    .thenReturn(null);
            CmsCategory existing = new CmsCategory();
            existing.setId(1L);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.CMS_CATEGORY), eq(CmsCategory.class), eq(1L))).thenReturn(existing);

            BusinessException ex = assertThrows(BusinessException.class,
                    () -> service.update(updateRequest("GARBAGE")));

            assertTrue(ex.getMessage().contains("栏目状态仅支持 ACTIVE / DISABLED"), ex.getMessage());
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), any(), any(), any()),
                    never());
        }
    }

    @Test
    void createShouldDefaultMissingStatusToActive() {
        CmsCategoryService service = service();
        AtomicReference<CmsCategory> inserted = new AtomicReference<>();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), any(), any(), any()))
                    .thenReturn(null);
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), any(), any()))
                    .thenAnswer(inv -> {
                        inserted.set(inv.getArgument(2));
                        return 1;
                    });

            assertDoesNotThrow(() -> service.create(createRequest(null)));

            assertTrue(CmsCategoryRules.validStatus(inserted.get().getStatus()),
                    "落库状态必须通过白名单");
            assertEquals(CmsCategoryRules.STATUS_ACTIVE, inserted.get().getStatus(),
                    "缺省状态回落 ACTIVE（与历史语义一致）");
        }
    }

    @Test
    void createShouldNormalizeLowercaseStatusToCanonicalUppercase() {
        CmsCategoryService service = service();
        AtomicReference<CmsCategory> inserted = new AtomicReference<>();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), any(), any(), any()))
                    .thenReturn(null);
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), any(), any()))
                    .thenAnswer(inv -> {
                        inserted.set(inv.getArgument(2));
                        return 1;
                    });

            assertDoesNotThrow(() -> service.create(createRequest(" disabled ")));

            assertEquals(CmsCategoryRules.STATUS_DISABLED, inserted.get().getStatus(),
                    "大小写/空白变体规范化为规范大写名（与 RecordStatus 口径一致）");
        }
    }

    @Test
    void updateShouldKeepExplicitDisabledStatus() {
        CmsCategoryService service = service();
        AtomicReference<CmsCategory> updated = new AtomicReference<>();
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), any(), any(), any()))
                    .thenReturn(null);
            CmsCategory existing = new CmsCategory();
            existing.setId(1L);
            existing.setStatus("ACTIVE");
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.CMS_CATEGORY), eq(CmsCategory.class), eq(1L))).thenReturn(existing);
            writers.when(() -> SqlWriters.updateById(any(DSLContext.class), any(), any(), any()))
                    .thenAnswer(inv -> {
                        updated.set(inv.getArgument(3));
                        return 1;
                    });

            assertDoesNotThrow(() -> service.update(updateRequest("DISABLED")));

            assertEquals(CmsCategoryRules.STATUS_DISABLED, updated.get().getStatus());
        }
    }
}
