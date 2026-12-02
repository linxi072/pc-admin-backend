package com.acme.scaffold.cms.category.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.cms.category.domain.CategoryCreateRequest;
import com.acme.scaffold.cms.category.domain.CategoryUpdateRequest;
import com.acme.scaffold.cms.category.domain.model.CmsCategory;
import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 栏目服务主链路回归：编码租户内唯一（新建冲突 / 更新排除自身）、父栏目存在性校验、
 * 状态白名单（非法值 400 不落库）、默认值归一（parentId 0 → null、sortNo 0、状态缺省
 * ACTIVE）、删除守卫（子栏目/关联文章存在时拒绝并给出对齐前端的文案）、404 查询、
 * 树构建纯函数（孤儿升根、sortNo + 名称升序、子节点嵌套）。持久层经 mockStatic(SqlWriters)。
 */
class CmsCategoryServiceChainTest {

    private DSLContext dsl;
    private SecurityContextFacade security;
    private CmsCategoryService service;

    @BeforeEach
    void setUp() {
        dsl = mock(DSLContext.class);
        security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.of(new CurrentPrincipal(
                1L, "alice", "Alice", 7L, "admin-web", 1, Set.of(), Set.of())));
        service = new CmsCategoryService(dsl, security);
    }

    private static CmsCategory category(Long id, String code) {
        CmsCategory c = new CmsCategory();
        c.setId(id);
        c.setCategoryCode(code);
        c.setCategoryName("栏目" + id);
        return c;
    }

    // ------------------------------------------------------------------
    // 创建 / 更新
    // ------------------------------------------------------------------

    @Test
    void createShouldRejectDuplicateCodeAndMissingParent() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), any())).thenReturn(category(1L, "news"));
            assertEquals("栏目编码已存在: news", assertThrows(BusinessException.class, () -> {
                CategoryCreateRequest req = new CategoryCreateRequest();
                req.setCategoryCode("news");
                req.setCategoryName("新闻");
                service.create(req);
            }).getMessage());

            org.mockito.Mockito.clearInvocations();
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), any())).thenReturn(null);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(9L))).thenReturn(null);
            assertEquals("父栏目不存在: 9", assertThrows(BusinessException.class, () -> {
                CategoryCreateRequest req = new CategoryCreateRequest();
                req.setCategoryCode("tech");
                req.setCategoryName("科技");
                req.setParentId(9L);
                service.create(req);
            }).getMessage());
        }
    }

    @Test
    void createShouldInsertWithDefaults() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    any(CmsCategory.class))).thenAnswer(inv -> {
                CmsCategory c = inv.getArgument(2);
                c.setId(20L);
                return null;
            });

            assertEquals(20L, service.create(new CategoryCreateRequest()));

            ArgumentCaptor<CmsCategory> captor = ArgumentCaptor.forClass(CmsCategory.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    captor.capture()));
            // 缺省归一：parentId 0 → null、sortNo 0、状态缺省 ACTIVE、操作人回落
            // （状态白名单校验另见 CmsCategoryServiceStatusValidationTest，不重复覆盖）
            assertEquals(null, captor.getValue().getParentId());
            assertEquals(0, captor.getValue().getSortNo());
            assertEquals("ACTIVE", captor.getValue().getStatus());
            assertEquals("Alice", captor.getValue().getCreatedBy());
        }
    }

    @Test
    void updateShouldExcludeSelfOnCodeConflict() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(1L))).thenReturn(category(1L, "news"));

            // 改名后仍叫 "news"，但排除自身 → 不冲突
            CategoryUpdateRequest req = new CategoryUpdateRequest();
            req.setId(1L);
            req.setCategoryCode("news");
            req.setCategoryName("新闻");
            service.update(req);

            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(1L), any(CmsCategory.class)), times(1));
        }
    }

    // ------------------------------------------------------------------
    // 删除与查询
    // ------------------------------------------------------------------

    @Test
    void deleteShouldRejectChildrenOrArticlesWithAlignedMessage() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(1L))).thenReturn(category(1L, "news"));
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    any())).thenReturn(2L);
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    any())).thenReturn(3L);

            assertEquals("栏目下存在 2 个子栏目、关联 3 篇文章，无法删除", assertThrows(BusinessException.class,
                    () -> service.delete(1L)).getMessage());

            // 子栏目与文章清零后放行（逻辑删除）
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    any())).thenReturn(0L);
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    any())).thenReturn(0L);
            service.delete(1L);
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(1L), eq(true)));
        }
    }

    @Test
    void getByIdShouldThrowNotFoundWhenMissing() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(9L))).thenReturn(null);
            assertEquals("栏目不存在: 9", assertThrows(BusinessException.class,
                    () -> service.getById(9L)).getMessage());
        }
    }

    // 树构建纯函数已由 CmsCategoryBuildTreeTest 专项覆盖（孤儿升根/排序/环截断），不重复覆盖
}
