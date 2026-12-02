package com.acme.scaffold.cms.article.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.cms.article.domain.ArticleVersionView;
import com.acme.scaffold.cms.article.domain.model.CmsArticle;
import com.acme.scaffold.cms.article.domain.model.CmsArticleVersion;
import com.acme.scaffold.cms.article.domain.rule.CmsVersionRules;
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
 * 文章版本历史（C4）回归：内容未变跳过重复快照、版本号取 max+1 分配、回滚写回主表
 * 时显式清空排期（快照不含排期字段）、目标版本为下线态时保留下线时间、回滚动作再
 * 固化新版本（内容不同时不被去重跳过）、三类拒绝（文章不存在 / 目标版本不存在 /
 * 回滚到当前版本）。持久层经 mockStatic(SqlWriters)。
 */
class CmsArticleVersionServiceChainTest {

    private DSLContext dsl;
    private SecurityContextFacade security;
    private CmsArticleVersionService service;

    @BeforeEach
    void setUp() {
        dsl = mock(DSLContext.class);
        security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.of(new CurrentPrincipal(
                1L, "alice", "Alice", 7L, "admin-web", 1, Set.of(), Set.of())));
        service = new CmsArticleVersionService(dsl, security);
    }

    private static CmsArticle article(Long id) {
        CmsArticle a = new CmsArticle();
        a.setId(id);
        a.setCategoryId(7L);
        a.setTitle("标题 v" + id);
        a.setSummary("摘要");
        a.setContent("正文");
        a.setStatus("DRAFT");
        a.setViewCount(5L);
        return a;
    }

    private static CmsArticleVersion version(int versionNo, CmsArticle source) {
        CmsArticleVersion v = new CmsArticleVersion();
        v.setVersionNo(versionNo);
        v.setArticleId(source.getId());
        v.setCategoryId(source.getCategoryId());
        v.setTitle(source.getTitle());
        v.setSummary(source.getSummary());
        v.setContent(source.getContent());
        v.setStatus(source.getStatus());
        v.setViewCount(source.getViewCount());
        return v;
    }

    @Test
    void snapshotShouldSkipWhenContentUnchanged() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            CmsArticle current = article(10L);
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE_VERSION), eq(CmsArticleVersion.class), any(), any()))
                    .thenReturn(List.of(version(1, current)));

            service.snapshot(current, "更新前快照");

            // 最新版本内容一致 → 跳过重复快照
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE_VERSION), any(CmsArticleVersion.class)), never());
        }
    }

    @Test
    void snapshotShouldInsertWithMaxVersionNoPlusOne() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            CmsArticle current = article(10L);
            CmsArticleVersion v1 = version(1, current);
            v1.setTitle("旧标题");
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE_VERSION), eq(CmsArticleVersion.class), any(), any()))
                    .thenReturn(List.of(v1));

            service.snapshot(current, "更新前快照");

            ArgumentCaptor<CmsArticleVersion> captor = ArgumentCaptor.forClass(CmsArticleVersion.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE_VERSION), captor.capture()));
            assertEquals(2, captor.getValue().getVersionNo());
            assertEquals(10L, captor.getValue().getArticleId());
            assertEquals("标题 v10", captor.getValue().getTitle());
            assertEquals("更新前快照", captor.getValue().getRemark());
            assertEquals("Alice", captor.getValue().getCreatedBy());
        }
    }

    @Test
    void listVersionsShouldReturnAscendingMappedViews() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            CmsArticle current = article(10L);
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE_VERSION), eq(CmsArticleVersion.class), any(), any()))
                    .thenReturn(List.of(version(1, current), version(2, current)));

            List<ArticleVersionView> views = service.listVersions(10L);

            assertEquals(2, views.size());
            assertEquals(1, views.get(0).getVersionNo());
            assertEquals(2, views.get(1).getVersionNo());
            assertEquals(10L, views.get(0).getArticleId());
        }
    }

    @Test
    void rollbackShouldRejectMissingArticleTargetAndCurrentVersion() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(null);
            assertEquals("文章不存在: 10", assertThrows(BusinessException.class,
                    () -> service.rollback(10L, 1)).getMessage());

            CmsArticle current = article(10L);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(current);
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE_VERSION), eq(CmsArticleVersion.class), any(), any()))
                    .thenReturn(List.of(version(1, current)));
            assertEquals("目标版本不存在: 99", assertThrows(BusinessException.class,
                    () -> service.rollback(10L, 99)).getMessage());
            assertEquals("目标版本即当前版本，无需回滚", assertThrows(BusinessException.class,
                    () -> service.rollback(10L, 1)).getMessage());
        }
    }

    @Test
    void rollbackShouldWriteBackWithNullsAndSnapshotNewVersion() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            CmsArticle current = article(10L);
            current.setTitle("标题 v2"); // 当前主表内容 = v2
            CmsArticle old = article(10L);
            old.setTitle("标题 v1");
            CmsArticleVersion v1 = version(1, old);
            CmsArticleVersion v2 = version(2, current);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(current);
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE_VERSION), eq(CmsArticleVersion.class), any(), any()))
                    .thenReturn(List.of(v1, v2));

            service.rollback(10L, 1);

            // 写回目标版本内容，显式清空排期；目标非 OFFLINE → 同时清下线时间
            ArgumentCaptor<CmsArticle> patch = ArgumentCaptor.forClass(CmsArticle.class);
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Set<String>> nulls = ArgumentCaptor.forClass(Set.class);
            writers.verify(() -> SqlWriters.updateByIdWithNulls(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE), eq(10L), patch.capture(), nulls.capture()));
            assertEquals("标题 v1", patch.getValue().getTitle());
            assertEquals(Set.of("scheduled_publish_at", "offline_at"), nulls.getValue());

            // 回滚动作固化新版本：内容与最新 v2 不同 → 不被去重跳过，versionNo = 3
            ArgumentCaptor<CmsArticleVersion> snap = ArgumentCaptor.forClass(CmsArticleVersion.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE_VERSION), snap.capture()));
            assertEquals(3, snap.getValue().getVersionNo());
            assertEquals("回滚自 v1", snap.getValue().getRemark());
        }
    }

    @Test
    void rollbackToOfflineVersionShouldKeepOfflineAt() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            CmsArticle current = article(10L);
            CmsArticle old = article(10L);
            old.setTitle("旧标题");
            CmsArticleVersion v1 = version(1, old);
            v1.setStatus("OFFLINE");
            CmsArticleVersion v2 = version(2, current);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(current);
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE_VERSION), eq(CmsArticleVersion.class), any(), any()))
                    .thenReturn(List.of(v1, v2));

            service.rollback(10L, 1);

            // 目标版本为 OFFLINE → 保留下线时间，仅清排期
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Set<String>> nulls = ArgumentCaptor.forClass(Set.class);
            writers.verify(() -> SqlWriters.updateByIdWithNulls(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE), eq(10L), any(CmsArticle.class), nulls.capture()));
            assertEquals(Set.of("scheduled_publish_at"), nulls.getValue());
        }
    }

    @Test
    void versionRulesShouldAllocateMonotonicNumbers() {
        assertEquals(1, CmsVersionRules.nextVersionNo(List.of()));
        assertEquals(4, CmsVersionRules.nextVersionNo(List.of(1, 3, 2)));
        assertEquals(1, CmsVersionRules.nextVersionNo(java.util.Arrays.asList(null, null)));
        assertTrue(CmsVersionRules.canRollback(2, 1));
        assertTrue(!CmsVersionRules.canRollback(1, 1));
    }
}
