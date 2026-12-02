package com.acme.scaffold.cms.article.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

import com.acme.scaffold.cms.article.domain.ArticleCreateRequest;
import com.acme.scaffold.cms.article.domain.ArticleSortItem;
import com.acme.scaffold.cms.article.domain.ArticleUpdateRequest;
import com.acme.scaffold.cms.article.domain.BatchMoveArticleRequest;
import com.acme.scaffold.cms.article.domain.BatchMoveArticleView;
import com.acme.scaffold.cms.article.domain.BatchRestoreArticleRequest;
import com.acme.scaffold.cms.article.domain.BatchRestoreArticleView;
import com.acme.scaffold.cms.article.domain.BatchSortArticleView;
import com.acme.scaffold.cms.article.domain.event.ArticlePublishedEvent;
import com.acme.scaffold.cms.article.domain.model.CmsArticle;
import com.acme.scaffold.cms.article.domain.rule.CmsArticleSortRules;
import com.acme.scaffold.cms.article.domain.rule.CmsBatchMoveRules;
import com.acme.scaffold.cms.article.domain.rule.CmsRecycleRules;
import com.acme.scaffold.cms.category.domain.model.CmsCategory;
import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.event.EventPublisher;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * CMS 文章服务主链路回归（模块首批测试）：创建默认 DRAFT 且作者回落当前操作人、
 * 直接以 PUBLISHED 创建补登发布时间并广播一次发布事件、未来排期归入 SCHEDULED 不广播、
 * 更新前固化版本快照且置空列显式声明（全量更新取消排期）、发布/下线幂等（重复调用
 * 不刷时间戳不重复广播）、重新发布显式清下线时间与排期、浏览计数失败仅告警不阻塞、
 * 定时发布逐条容错（缺失文章跳过）、批量移动/排序/恢复的归一去重与缺失跳过、
 * 回收站恢复的悬挂栏目守卫、彻底删除级联清理版本与预览令牌（物理删除）。
 * 持久层经 mockStatic(SqlWriters)。
 */
class CmsArticleServiceChainTest {

    private DSLContext dsl;
    private SecurityContextFacade security;
    private EventPublisher eventPublisher;
    private CmsArticleVersionService versionService;
    private CmsArticleService service;

    @BeforeEach
    void setUp() {
        dsl = mock(DSLContext.class);
        security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.of(new CurrentPrincipal(
                1L, "alice", "Alice", 7L, "admin-web", 1, Set.of(), Set.of())));
        eventPublisher = mock(EventPublisher.class);
        versionService = mock(CmsArticleVersionService.class);
        service = new CmsArticleService(dsl, security, eventPublisher, versionService);
    }

    private static ArticleCreateRequest createReq(Long categoryId, String status,
                                                  LocalDateTime scheduledAt) {
        ArticleCreateRequest req = new ArticleCreateRequest();
        req.setCategoryId(categoryId);
        req.setTitle("发布公告");
        req.setContent("<p>正文</p>");
        req.setStatus(status);
        req.setScheduledPublishAt(scheduledAt);
        return req;
    }

    private static CmsCategory category(Long id) {
        CmsCategory c = new CmsCategory();
        c.setId(id);
        return c;
    }

    private static CmsArticle article(Long id, String status) {
        CmsArticle a = new CmsArticle();
        a.setId(id);
        a.setCategoryId(7L);
        a.setTitle("标题");
        a.setStatus(status);
        a.setDeleted(0);
        return a;
    }

    // ------------------------------------------------------------------
    // 创建
    // ------------------------------------------------------------------

    @Test
    void createShouldInsertDraftWithAuthorFallbackAndNoEvent() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(7L))).thenReturn(category(7L));
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    any(CmsArticle.class))).thenAnswer(inv -> {
                CmsArticle a = inv.getArgument(2);
                a.setId(10L);
                return null;
            });

            Long id = service.create(createReq(7L, "DRAFT", null));

            assertEquals(10L, id);
            ArgumentCaptor<CmsArticle> captor = ArgumentCaptor.forClass(CmsArticle.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    captor.capture()));
            assertEquals("DRAFT", captor.getValue().getStatus());
            // 作者缺省回落当前操作人 displayName；浏览计数清零起步
            assertEquals("Alice", captor.getValue().getAuthor());
            assertEquals(0L, captor.getValue().getViewCount());
            assertEquals("Alice", captor.getValue().getCreatedBy());
            verify(eventPublisher, never()).publish(any());
        }
    }

    @Test
    void createPublishedShouldStampPublishedAtAndBroadcastOnce() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(7L))).thenReturn(category(7L));
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    any(CmsArticle.class))).thenAnswer(inv -> {
                CmsArticle a = inv.getArgument(2);
                a.setId(11L);
                return null;
            });

            service.create(createReq(7L, "PUBLISHED", null));

            ArgumentCaptor<CmsArticle> captor = ArgumentCaptor.forClass(CmsArticle.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    captor.capture()));
            assertEquals("PUBLISHED", captor.getValue().getStatus());
            assertNotNull(captor.getValue().getPublishedAt());

            ArgumentCaptor<ArticlePublishedEvent> event = ArgumentCaptor.forClass(ArticlePublishedEvent.class);
            verify(eventPublisher, times(1)).publish(event.capture());
            assertEquals(11L, event.getValue().getArticleId());
            assertEquals("cms", event.getValue().getSource());
            assertEquals(7L, event.getValue().getCategoryId());
        }
    }

    @Test
    void createWithFutureScheduleShouldBecomeScheduledWithoutEvent() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(7L))).thenReturn(category(7L));
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    any(CmsArticle.class))).thenAnswer(inv -> {
                CmsArticle a = inv.getArgument(2);
                a.setId(12L);
                return null;
            });

            service.create(createReq(7L, "DRAFT", LocalDateTime.now().plusDays(1)));

            ArgumentCaptor<CmsArticle> captor = ArgumentCaptor.forClass(CmsArticle.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    captor.capture()));
            assertEquals("SCHEDULED", captor.getValue().getStatus());
            // SCHEDULED 非 PUBLISHED：不补登发布时间、不广播
            assertNotNull(captor.getValue().getScheduledPublishAt());
            verify(eventPublisher, never()).publish(any());
        }
    }

    @Test
    void createShouldRejectMissingOrNullCategory() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(7L))).thenReturn(null);

            assertEquals("所属栏目不能为空", assertThrows(BusinessException.class,
                    () -> service.create(createReq(null, "DRAFT", null))).getMessage());
            assertEquals("所属栏目不存在: 7", assertThrows(BusinessException.class,
                    () -> service.create(createReq(7L, "DRAFT", null))).getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 更新 / 发布 / 下线
    // ------------------------------------------------------------------

    @Test
    void updateShouldSnapshotThenApplyNullColumnsAndBroadcastOnTransition() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            CmsArticle existing = article(10L, "DRAFT");
            existing.setOfflineAt(LocalDateTime.now().minusDays(1));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(existing);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(7L))).thenReturn(category(7L));

            ArticleUpdateRequest req = new ArticleUpdateRequest();
            req.setId(10L);
            req.setCategoryId(7L);
            req.setTitle("新标题");
            req.setStatus("PUBLISHED");
            req.setScheduledPublishAt(null);

            service.update(req);

            // C4：更新前固化快照
            ArgumentCaptor<CmsArticle> snapshot = ArgumentCaptor.forClass(CmsArticle.class);
            verify(versionService, times(1)).snapshot(snapshot.capture(), eq("更新前快照"));
            assertEquals(10L, snapshot.getValue().getId());

            // 全量更新语义：未传排期即取消排期；转出 OFFLINE 须清下线时间——置空列显式声明
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Set<String>> nulls = ArgumentCaptor.forClass(Set.class);
            writers.verify(() -> SqlWriters.updateByIdWithNulls(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE), eq(10L), any(CmsArticle.class), nulls.capture()));
            assertEquals(Set.of("scheduled_publish_at", "offline_at"), nulls.getValue());

            // DRAFT → PUBLISHED：补登发布时间并广播一次
            verify(eventPublisher, times(1)).publish(any(ArticlePublishedEvent.class));
        }
    }

    @Test
    void publishShouldBeNoopWhenAlreadyPublished() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(article(10L, "PUBLISHED"));

            service.publish(10L);

            // 幂等：不刷新 publishedAt、不重复广播事件
            writers.verify(() -> SqlWriters.updateByIdWithNulls(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE), eq(10L), any(CmsArticle.class), any()), never());
            verify(eventPublisher, never()).publish(any());
        }
    }

    @Test
    void publishFromOfflineShouldClearOfflineAndSchedule() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            CmsArticle existing = article(10L, "OFFLINE");
            existing.setOfflineAt(LocalDateTime.now().minusDays(2));
            existing.setScheduledPublishAt(LocalDateTime.now().plusDays(1));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(existing);

            service.publish(10L);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<Set<String>> nulls = ArgumentCaptor.forClass(Set.class);
            writers.verify(() -> SqlWriters.updateByIdWithNulls(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE), eq(10L), any(CmsArticle.class), nulls.capture()));
            assertEquals(Set.of("offline_at", "scheduled_publish_at"), nulls.getValue());
            assertNotNull(existing.getPublishedAt());
            verify(eventPublisher, times(1)).publish(any(ArticlePublishedEvent.class));
        }
    }

    @Test
    void offlineShouldStampOfflineAtAndStayIdempotent() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(article(10L, "DRAFT"));

            service.offline(10L);
            service.offline(10L); // 已下线：幂等跳过

            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(10L), any(CmsArticle.class)), times(1));
        }
    }

    // ------------------------------------------------------------------
    // 浏览计数与定时发布
    // ------------------------------------------------------------------

    @Test
    void incrementViewCountShouldSwallowDatabaseFailure() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            when(dsl.update(any())).thenThrow(new RuntimeException("db down"));

            // 失败仅告警不阻塞（乐观自增，不向调用方传播异常）
            service.incrementViewCount(10L);
        }
    }

    @Test
    void publishDueShouldPublishDueAndSkipMissing() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), any()))
                    .thenReturn(List.of(article(10L, "SCHEDULED"), article(11L, "SCHEDULED")));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(article(10L, "SCHEDULED"));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(11L))).thenReturn(null);

            int published = service.publishDue();

            assertEquals(1, published);
            // 命中的 SCHEDULED 走 publish 语义（显式清下线时间与排期）并广播
            writers.verify(() -> SqlWriters.updateByIdWithNulls(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE), eq(10L), any(CmsArticle.class), any()), times(1));
            verify(eventPublisher, times(1)).publish(any(ArticlePublishedEvent.class));
        }
    }

    // ------------------------------------------------------------------
    // 批量操作与回收站
    // ------------------------------------------------------------------

    @Test
    void batchMoveShouldValidateAndSkipMissing() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            assertEquals("待移动文章不能为空，单次最多 " + CmsBatchMoveRules.MAX_IDS + " 篇",
                    assertThrows(BusinessException.class,
                            () -> service.batchMove(new BatchMoveArticleRequest())).getMessage());
            BatchMoveArticleRequest noTarget = new BatchMoveArticleRequest();
            noTarget.setIds(List.of(5L));
            assertEquals("目标栏目不能为空", assertThrows(BusinessException.class,
                    () -> service.batchMove(noTarget)).getMessage());

            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(7L))).thenReturn(category(7L));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(5L))).thenReturn(article(5L, "DRAFT"));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(99L))).thenReturn(null);

            BatchMoveArticleRequest req = new BatchMoveArticleRequest();
            req.setIds(List.of(5L, 5L, 99L)); // 去重后 [5, 99]
            req.setCategoryId(7L);

            BatchMoveArticleView view = service.batchMove(req);

            assertEquals(1, view.getMoved());
            assertEquals(List.of(99L), view.getSkippedIds());
            ArgumentCaptor<CmsArticle> patch = ArgumentCaptor.forClass(CmsArticle.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(5L), patch.capture()));
            assertEquals(7L, patch.getValue().getCategoryId());
        }
    }

    @Test
    void restoreShouldGuardRecycledExistenceAndCategory() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), any())).thenReturn(null);
            assertEquals("回收站中不存在该文章: 10", assertThrows(BusinessException.class,
                    () -> service.restore(10L)).getMessage());

            // 文章在回收站，但栏目已删除 → 拒绝恢复（悬挂守卫）
            CmsArticle recycled = article(10L, "DRAFT");
            recycled.setDeleted(1);
            recycled.setCategoryId(7L);
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), any())).thenReturn(recycled);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(7L))).thenReturn(null);
            assertEquals("所属栏目已不存在，请先恢复栏目再恢复文章: 7", assertThrows(BusinessException.class,
                    () -> service.restore(10L)).getMessage());

            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(7L))).thenReturn(category(7L));
            service.restore(10L);
            ArgumentCaptor<CmsArticle> patch = ArgumentCaptor.forClass(CmsArticle.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(10L), patch.capture()));
            assertEquals(0, patch.getValue().getDeleted());
        }
    }

    @Test
    void batchRestoreShouldSkipMissingAndOrphaned() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            assertEquals("待恢复文章不能为空，单次最多 " + CmsRecycleRules.MAX_IDS + " 篇",
                    assertThrows(BusinessException.class,
                            () -> service.batchRestore(new BatchRestoreArticleRequest())).getMessage());

            // 归一保序 [10, 11]，循环按序逐条 findRecycled：首调命中、次调未命中
            // （Condition 渲染仅含占位符 ?，无法按 id 值路由桩）
            CmsArticle recycled = article(10L, "DRAFT");
            recycled.setDeleted(1);
            recycled.setCategoryId(7L);
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), any())).thenReturn(recycled, null);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_CATEGORY),
                    eq(CmsCategory.class), eq(7L))).thenReturn(category(7L));

            BatchRestoreArticleRequest req = new BatchRestoreArticleRequest();
            req.setIds(List.of(10L, 11L));

            BatchRestoreArticleView view = service.batchRestore(req);

            assertEquals(1, view.getRestored());
            assertEquals(List.of(11L), view.getSkippedIds());
        }
    }

    @Test
    void purgeShouldCascadeVersionsTokensAndPhysicallyDelete() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), any())).thenReturn(null);
            assertEquals("回收站中不存在该文章: 10", assertThrows(BusinessException.class,
                    () -> service.purge(10L)).getMessage());

            CmsArticle recycled = article(10L, "DRAFT");
            recycled.setDeleted(1);
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), any())).thenReturn(recycled);

            service.purge(10L);

            // 级联物理清理版本快照与预览令牌，主表走非逻辑删除分支
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.CMS_ARTICLE_VERSION), eq("article_id"), eq(10L)));
            writers.verify(() -> SqlWriters.deleteByColumn(any(DSLContext.class),
                    eq(SqlTables.CMS_PREVIEW_TOKEN), eq("article_id"), eq(10L)));
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(10L), eq(false)));
        }
    }

    @Test
    void reorderShouldDedupeNormalizeAndSkipMissing() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            assertEquals("排序项不能为空，单次最多 " + CmsArticleSortRules.MAX_ITEMS + " 篇",
                    assertThrows(BusinessException.class, () -> service.reorder(List.of())).getMessage());

            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(5L))).thenReturn(article(5L, "DRAFT"));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(99L))).thenReturn(null);

            BatchSortArticleView view = service.reorder(List.of(
                    new ArticleSortItem(5L, 10),
                    new ArticleSortItem(5L, 20), // 重复 id 去重，保留首次出现的排序号
                    new ArticleSortItem(99L, 3)));

            assertEquals(1, view.getSorted());
            assertEquals(List.of(99L), view.getSkippedIds());
            ArgumentCaptor<CmsArticle> patch = ArgumentCaptor.forClass(CmsArticle.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(5L), patch.capture()));
            assertEquals(10, patch.getValue().getSortNo());
        }
    }
}
