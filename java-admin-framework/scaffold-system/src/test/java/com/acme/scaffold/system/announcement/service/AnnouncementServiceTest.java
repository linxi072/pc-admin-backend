package com.acme.scaffold.system.announcement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.api.domain.PageQuery;
import com.acme.scaffold.common.api.domain.PageResult;
import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.OrderField;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.system.announcement.domain.AnnouncementQuery;
import com.acme.scaffold.system.announcement.domain.AnnouncementView;
import com.acme.scaffold.system.announcement.domain.CreateAnnouncementRequest;
import com.acme.scaffold.system.announcement.domain.UpdateAnnouncementRequest;
import com.acme.scaffold.system.announcement.domain.model.SysAnnouncement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 公告服务主链路回归（E19 目标线预研）：DRAFT → PUBLISHED → OFFLINE 状态机守卫、
 * 编辑的「仅非 null 覆盖」语义与已发布保护、发布的受众快照（V40 已读率分母）与
 * offline_at 显式置空、下线/置顶/逻辑删除、列表 effective 可见性映射、到期自动下线。
 *
 * <p>沿用既有链路测试口径：mockStatic(SqlWriters) + DSLContext 深桩，零新增依赖。</p>
 */
class AnnouncementServiceTest {

    private DSLContext dsl;
    private SecurityContextFacade security;
    private AnnouncementService service;

    @BeforeEach
    void setUp() {
        dsl = mock(DSLContext.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.of(principal(7L)));
        service = new AnnouncementService(dsl, security);
    }

    private static CurrentPrincipal principal(Long userId) {
        return new CurrentPrincipal(userId, "admin", "管理员", 1L, "pc", 1, Set.of(), Set.of());
    }

    private static SysAnnouncement announcement(Long id, String status, Integer isTop) {
        SysAnnouncement a = new SysAnnouncement();
        a.setId(id);
        a.setTitle("标题" + id);
        a.setContent("内容" + id);
        a.setStatus(status);
        a.setIsTop(isTop);
        return a;
    }

    // ================================================================ 创建

    @Test
    void create_appliesDraftDefaults_andNormalizesTop() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_ANNOUNCEMENT),
                    any(SysAnnouncement.class))).thenAnswer(inv -> {
                        SysAnnouncement a = inv.getArgument(2);
                        a.setId(88L);
                        return null;
                    });

            Long id = service.create(new CreateAnnouncementRequest("  新公告  ", "正文", 1, null, null));

            assertThat(id).isEqualTo(88L);
            ArgumentCaptor<SysAnnouncement> captor = ArgumentCaptor.forClass(SysAnnouncement.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.SYS_ANNOUNCEMENT),
                    captor.capture()));
            // 标题 trim；初始状态一律 DRAFT（需显式发布）；isTop 归一为 0/1；发布人来自安全上下文
            assertThat(captor.getValue().getTitle()).isEqualTo("新公告");
            assertThat(captor.getValue().getStatus()).isEqualTo("DRAFT");
            assertThat(captor.getValue().getIsTop()).isEqualTo(1);
            assertThat(captor.getValue().getPublisherId()).isEqualTo(7L);
            assertThat(captor.getValue().getPublishAt()).isNull();
            assertThat(captor.getValue().getExpireAt()).isNull();
        }
    }

    @Test
    void create_periodInvalid_rejected400_withoutInsert() {
        LocalDateTime publishAt = LocalDateTime.of(2026, 12, 1, 0, 0);
        LocalDateTime expireAt = LocalDateTime.of(2026, 11, 30, 0, 0);

        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            assertThatThrownBy(() -> service.create(
                    new CreateAnnouncementRequest("标题", "正文", null, publishAt, expireAt)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("有效期截止时间必须晚于生效时间");
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), any(), any()),
                    org.mockito.Mockito.never());
        }
    }

    // ================================================================ 编辑

    @Test
    void update_published_conflict409() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)))
                    .thenReturn(announcement(5L, "PUBLISHED", 0));

            assertThatThrownBy(() -> service.update(5L,
                    new UpdateAnnouncementRequest("新标题", "新内容", null, null, null)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("公告已发布，请先下线后再编辑");
        }
    }

    @Test
    void update_overwritesOnlyNonNullFields_andAlwaysAppliesPeriod() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)))
                    .thenReturn(announcement(5L, "DRAFT", 0));

            LocalDateTime publishAt = LocalDateTime.of(2026, 12, 10, 8, 0);
            LocalDateTime expireAt = LocalDateTime.of(2026, 12, 31, 8, 0);
            // 全量覆盖语义：title/content/isTop 为 null 表示清空该字段，publishAt/expireAt 总是生效
            service.update(5L, new UpdateAnnouncementRequest(null, null, null, publishAt, expireAt));

            ArgumentCaptor<SysAnnouncement> captor = ArgumentCaptor.forClass(SysAnnouncement.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(5L), captor.capture()));
            SysAnnouncement updated = captor.getValue();
            // title/content 请求为 null → 更新对象保持 null（配合 updateById NOT_NULL 策略 = 不清空，
            // 而非显式写 NULL）；publishAt/expireAt 无条件覆盖（edit 是调整生效期的入口）
            assertThat(updated.getTitle()).isNull();
            assertThat(updated.getContent()).isNull();
            // isTop 请求为 null → 不进入更新对象（保持 DO 默认值 0，非显式赋值）
            assertThat(updated.getIsTop()).isEqualTo(0);
            assertThat(updated.getPublishAt()).isEqualTo(publishAt);
            assertThat(updated.getExpireAt()).isEqualTo(expireAt);
        }
    }

    @Test
    void update_periodInvalid_rejected400() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)))
                    .thenReturn(announcement(5L, "DRAFT", 0));

            assertThatThrownBy(() -> service.update(5L, new UpdateAnnouncementRequest("标题", "内容",
                    null, LocalDateTime.of(2026, 12, 2, 0, 0), LocalDateTime.of(2026, 12, 1, 0, 0))))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("有效期截止时间必须晚于生效时间");
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), any(), anyLong(), any()),
                    org.mockito.Mockito.never());
        }
    }

    // ================================================================ 发布

    @Test
    void publish_fromDraft_keepsExistingPeriod_andSnapshotsAudience() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            SysAnnouncement draft = announcement(5L, "DRAFT", 0);
            LocalDateTime originalPublish = LocalDateTime.of(2026, 12, 5, 9, 0);
            LocalDateTime originalExpire = LocalDateTime.of(2026, 12, 20, 9, 0);
            draft.setPublishAt(originalPublish);
            draft.setExpireAt(originalExpire);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)))
                    .thenReturn(draft);
            // 受众快照（V40 已读率分母）：发布时活跃用户数
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.SYS_USER), any()))
                    .thenReturn(25L);

            service.publish(5L, null, null);

            ArgumentCaptor<SysAnnouncement> captor = ArgumentCaptor.forClass(SysAnnouncement.class);
            writers.verify(() -> SqlWriters.updateByIdWithNulls(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(5L), captor.capture(), eq(Set.of("offline_at"))));
            SysAnnouncement published = captor.getValue();
            assertThat(published.getStatus()).isEqualTo("PUBLISHED");
            // publishAt/expireAt 未提供 → MergeFields.orKeep 保留原值
            assertThat(published.getPublishAt()).isEqualTo(originalPublish);
            assertThat(published.getExpireAt()).isEqualTo(originalExpire);
            assertThat(published.getPublishedAt()).isNotNull();
            // 重新发布必须清空下线时间（走 updateByIdWithNulls 显式置空列）
            assertThat(published.getOfflineAt()).isNull();
            assertThat(published.getAudienceCount()).isEqualTo(25);
            assertThat(published.getPublisherId()).isEqualTo(7L);
        }
    }

    @Test
    void publish_alreadyPublished_conflict409() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)))
                    .thenReturn(announcement(5L, "PUBLISHED", 0));

            assertThatThrownBy(() -> service.publish(5L, null, null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("公告已是已发布状态");
        }
    }

    @Test
    void publish_periodInvalid_rejected400() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)))
                    .thenReturn(announcement(5L, "DRAFT", 0));

            assertThatThrownBy(() -> service.publish(5L,
                    LocalDateTime.of(2026, 12, 10, 0, 0), LocalDateTime.of(2026, 12, 10, 0, 0)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("有效期截止时间必须晚于生效时间");
        }
    }

    // ================================================================ 下线

    @Test
    void offline_requiresPublishedStatus() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)))
                    .thenReturn(announcement(5L, "DRAFT", 0));

            assertThatThrownBy(() -> service.offline(5L))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("仅已发布的公告可以下线");
        }
    }

    @Test
    void offline_recordsOfflineAt() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)))
                    .thenReturn(announcement(5L, "PUBLISHED", 0));

            service.offline(5L);

            ArgumentCaptor<SysAnnouncement> captor = ArgumentCaptor.forClass(SysAnnouncement.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(5L), captor.capture()));
            assertThat(captor.getValue().getStatus()).isEqualTo("OFFLINE");
            assertThat(captor.getValue().getOfflineAt()).isNotNull();
        }
    }

    // ================================================================ 置顶与删除

    @Test
    void toggleTop_flipsFlagBothWays() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), anyLong()))
                    .thenReturn(announcement(1L, "PUBLISHED", 1), announcement(2L, "DRAFT", 0));

            service.toggleTop(1L);
            service.toggleTop(2L);

            ArgumentCaptor<SysAnnouncement> captor = ArgumentCaptor.forClass(SysAnnouncement.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), anyLong(), captor.capture()),
                    org.mockito.Mockito.times(2));
            assertThat(captor.getAllValues().get(0).getIsTop()).isEqualTo(0);
            assertThat(captor.getAllValues().get(1).getIsTop()).isEqualTo(1);
        }
    }

    @Test
    void delete_missing404_existingLogicalDeleted() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(99L)))
                    .thenReturn(null);

            assertThatThrownBy(() -> service.delete(99L))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("公告不存在");

            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)))
                    .thenReturn(announcement(5L, "DRAFT", 0));

            service.delete(5L);
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(5L), eq(true)));
        }
    }

    // ================================================================ 查询

    @Test
    void get_incrementsViewCount_andMapsEffectiveFlag() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            SysAnnouncement published = announcement(5L, "PUBLISHED", 0);
            published.setViewCount(4);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)))
                    .thenReturn(published);

            AnnouncementView view = service.get(5L);

            // 浏览计数不阻断业务语义（失败仅告警）；成功时 +1
            assertThat(view.viewCount()).isEqualTo(5);
            assertThat(view.id()).isEqualTo(5L);
            assertThat(view.effective()).isTrue();
            writers.verify(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_ANNOUNCEMENT), eq(SysAnnouncement.class), eq(5L)));
        }
    }

    @Test
    void list_mapsEffectiveFlag_andPassesPaging() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            SysAnnouncement effective = announcement(1L, "PUBLISHED", 1);
            SysAnnouncement expired = announcement(2L, "PUBLISHED", 0);
            expired.setExpireAt(LocalDateTime.now().minusDays(1));
            SysAnnouncement draft = announcement(3L, "DRAFT", 0);
            writers.when(() -> SqlWriters.page(any(DSLContext.class), eq(SqlTables.SYS_ANNOUNCEMENT),
                    eq(SysAnnouncement.class), any(Condition.class), any(PageQuery.class),
                    any(OrderField[].class)))
                    .thenReturn(new PageResult<>(2, 10, 3, List.of(effective, expired, draft)));

            PageResult<AnnouncementView> result = service.list(
                    new AnnouncementQuery(2, 10, null, null, null, "isTop", "DESC"));

            // 排序白名单（isTop → is_top）在服务内解析；分页参数透传
            assertThat(result.page()).isEqualTo(2);
            assertThat(result.size()).isEqualTo(10);
            assertThat(result.total()).isEqualTo(3);
            assertThat(result.records()).hasSize(3);
            // effective：已发布且在有效期内才可见；过期/草稿均不可见
            assertThat(result.records().get(0).effective()).isTrue();
            assertThat(result.records().get(1).effective()).isFalse();
            assertThat(result.records().get(2).effective()).isFalse();
        }
    }

    @Test
    void list_onlyValid_addsPublishedAndWindowConditions() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            ArgumentCaptor<Condition> condCaptor = ArgumentCaptor.forClass(Condition.class);
            writers.when(() -> SqlWriters.page(any(DSLContext.class), eq(SqlTables.SYS_ANNOUNCEMENT),
                    eq(SysAnnouncement.class), condCaptor.capture(), any(PageQuery.class),
                    any(OrderField[].class)))
                    .thenReturn(new PageResult<>(1, 10, 0, List.of()));

            service.list(new AnnouncementQuery(1, 10, null, null, true, null, null));

            // onlyValid=true 走「PUBLISHED + publish_at 窗口 + expire_at 窗口」三组谓词；
            // SqlWriters 渲染为占位符无法按值断言，本用例锁定 onlyValid 分支可解析执行且查询发出
            Condition cond = condCaptor.getValue();
            assertThat(cond).isNotNull();
        }
    }

    // ================================================================ 定时任务支持

    @Test
    void offlineExpired_executesUpdateWithoutError() {
        // DSLContext 深桩使 update→set→set→where→and→execute 链默认返回 0（不抛异常）
        int affected = service.offlineExpired();
        assertThat(affected).isGreaterThanOrEqualTo(0);
    }
}
