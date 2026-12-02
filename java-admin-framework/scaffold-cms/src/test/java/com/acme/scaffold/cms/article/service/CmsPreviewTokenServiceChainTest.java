package com.acme.scaffold.cms.article.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.cms.article.domain.ArticleView;
import com.acme.scaffold.cms.article.domain.PreviewTokenView;
import com.acme.scaffold.cms.article.domain.model.CmsArticle;
import com.acme.scaffold.cms.article.domain.model.CmsPreviewToken;
import com.acme.scaffold.cms.article.domain.rule.CmsPreviewTokenRules;
import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 草稿预览令牌（C6）回归：生成令牌（文章须存在、无连字符 32 位十六进制、TTL 缺省
 * 24h、非法/0 负 TTL 回落默认）、校验统一 404 语义（格式非法 / 令牌不存在 / 已过期 /
 * 文章已删除均同一文案，不泄露令牌有效性）、有效令牌返回文章视图。持久层经
 * mockStatic(SqlWriters)。
 */
class CmsPreviewTokenServiceChainTest {

    private DSLContext dsl;
    private SecurityContextFacade security;
    private CmsPreviewTokenService service;

    @BeforeEach
    void setUp() {
        dsl = mock(DSLContext.class);
        security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.of(new CurrentPrincipal(
                1L, "alice", "Alice", 7L, "admin-web", 1, Set.of(), Set.of())));
        service = new CmsPreviewTokenService(dsl, security);
    }

    private static String validToken() {
        return CmsPreviewTokenRules.generateToken();
    }

    private static CmsArticle article() {
        CmsArticle a = new CmsArticle();
        a.setId(10L);
        a.setCategoryId(7L);
        a.setTitle("草稿标题");
        a.setStatus("DRAFT");
        a.setViewCount(0L);
        return a;
    }

    // ------------------------------------------------------------------
    // 生成
    // ------------------------------------------------------------------

    @Test
    void generateShouldRejectMissingArticle() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(99L))).thenReturn(null);
            assertEquals("文章不存在: 99", assertThrows(BusinessException.class,
                    () -> service.generate(99L, 24)).getMessage());
        }
    }

    @Test
    void generateShouldInsertTokenWithDefaultOrGivenTtl() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(article());
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_PREVIEW_TOKEN),
                    any(CmsPreviewToken.class))).thenAnswer(inv -> {
                CmsPreviewToken t = inv.getArgument(2);
                t.setId(1L);
                return null;
            });

            LocalDateTime before = LocalDateTime.now();
            PreviewTokenView view = service.generate(10L, null);

            ArgumentCaptor<CmsPreviewToken> captor = ArgumentCaptor.forClass(CmsPreviewToken.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_PREVIEW_TOKEN),
                    captor.capture()), times(1));
            // 令牌为无连字符 32 位十六进制；TTL null 回落默认 24h
            assertTrue(CmsPreviewTokenRules.validFormat(captor.getValue().getToken()));
            assertTrue(captor.getValue().getExpiresAt().isAfter(before.plusHours(23)));
            assertTrue(captor.getValue().getExpiresAt().isBefore(before.plusHours(25)));
            assertEquals("Alice", captor.getValue().getCreatedBy());
            assertEquals(10L, view.getArticleId());
            assertEquals(captor.getValue().getToken(), view.getToken());
            assertNotNull(view.getExpiresAt());
        }
    }

    @Test
    void generateShouldClampNonPositiveTtlToDefault() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(article());
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.CMS_PREVIEW_TOKEN),
                    any(CmsPreviewToken.class))).thenAnswer(inv -> null);

            LocalDateTime before = LocalDateTime.now();
            PreviewTokenView view = service.generate(10L, 0); // 非法 TTL → 默认 24h

            assertTrue(view.getExpiresAt().isAfter(before.plusHours(23)));
        }
    }

    // ------------------------------------------------------------------
    // 校验（统一 404，不泄露令牌有效性）
    // ------------------------------------------------------------------

    @Test
    void resolveShouldRejectInvalidFormat() {
        assertEquals("预览令牌无效或已过期", assertThrows(BusinessException.class,
                () -> service.resolve("short-token")).getMessage());
        assertEquals("预览令牌无效或已过期", assertThrows(BusinessException.class,
                () -> service.resolve(null)).getMessage());
    }

    @Test
    void resolveShouldRejectMissingExpiredOrDeletedArticle() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            String token = validToken();
            // 令牌不存在
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.CMS_PREVIEW_TOKEN),
                    eq(CmsPreviewToken.class), any())).thenReturn(null);
            assertEquals("预览令牌无效或已过期", assertThrows(BusinessException.class,
                    () -> service.resolve(token)).getMessage());

            // 已过期（expiresAt 早于 now）
            CmsPreviewToken expired = new CmsPreviewToken();
            expired.setArticleId(10L);
            expired.setToken(token);
            expired.setExpiresAt(LocalDateTime.now().minusHours(1));
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.CMS_PREVIEW_TOKEN),
                    eq(CmsPreviewToken.class), any())).thenReturn(expired);
            assertEquals("预览令牌无效或已过期", assertThrows(BusinessException.class,
                    () -> service.resolve(token)).getMessage());

            // 令牌有效但文章已删除
            expired.setExpiresAt(LocalDateTime.now().plusHours(1));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(null);
            assertEquals("预览令牌无效或已过期", assertThrows(BusinessException.class,
                    () -> service.resolve(token)).getMessage());
        }
    }

    @Test
    void resolveShouldReturnArticleViewForValidToken() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            CmsPreviewToken token = new CmsPreviewToken();
            token.setArticleId(10L);
            token.setToken(validToken());
            token.setExpiresAt(LocalDateTime.now().plusHours(1));
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.CMS_PREVIEW_TOKEN),
                    eq(CmsPreviewToken.class), any())).thenReturn(token);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.CMS_ARTICLE),
                    eq(CmsArticle.class), eq(10L))).thenReturn(article());

            ArticleView view = service.resolve(token.getToken());

            assertEquals(10L, view.getId());
            assertEquals("草稿标题", view.getTitle());
            assertEquals("DRAFT", view.getStatus());
        }
    }
}
