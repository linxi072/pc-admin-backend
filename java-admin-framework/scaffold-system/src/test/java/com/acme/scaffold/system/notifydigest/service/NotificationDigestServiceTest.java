package com.acme.scaffold.system.notifydigest.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.notification.Channel;
import com.acme.scaffold.common.notification.NotificationMessage;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.system.notifypref.service.NotificationPreferenceService;
import com.acme.scaffold.system.notification.config.NotificationDigestProperties;
import com.acme.scaffold.system.notifydigest.domain.model.SysNotificationDigest;
import com.acme.scaffold.system.user.domain.model.SysUser;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 通知聚合摘要应用服务回归（E21 目标线预研）：shouldDigest 纯预检（开关/类型白名单/
 * 渠道与目标形态）、enqueue 合并写入（查现存 → 更新或插入、item_count 全量累加、
 * items_json 保留最近 maxItems 条、达阈值随结果刷新）、EMAIL/SMS「全映射才聚合」、
 * findDue 兜底刷新、buildDigestMessage 渠道差异化构造（IN_APP/EMAIL/SMS，地址投递时
 * 现查，缺失/null 防御）、delete 物理删除一次性投递语义。
 */
class NotificationDigestServiceTest {

    private DSLContext dsl;
    private NotificationDigestProperties properties;
    private NotificationPreferenceService preferenceService;
    private NotificationDigestService service;

    @BeforeEach
    void setUp() {
        dsl = mock(DSLContext.class);
        properties = new NotificationDigestProperties();
        preferenceService = mock(NotificationPreferenceService.class);
        service = new NotificationDigestService(dsl, properties, preferenceService,
                new com.fasterxml.jackson.databind.ObjectMapper());
    }

    private static NotificationMessage inApp(Long... receiverIds) {
        return new NotificationMessage(Channel.IN_APP, "工单提醒", "内容", "NOTICE",
                List.of(receiverIds), null, null, null, null, null, null);
    }

    private static SysNotificationDigest row(Long id, Long userId, String channel, int itemCount, String itemsJson) {
        SysNotificationDigest r = new SysNotificationDigest();
        r.setId(id);
        r.setUserId(userId);
        r.setChannel(channel);
        r.setMsgType("NOTICE");
        r.setItemCount(itemCount);
        r.setItemsJson(itemsJson);
        return r;
    }

    // ================================================================ shouldDigest 预检

    @Test
    void shouldDigest_switchOffOrNullMessage_false() {
        properties.setEnabled(false);
        assertThat(service.isEnabled()).isFalse();
        assertThat(service.shouldDigest(null)).isFalse();
        assertThat(service.shouldDigest(inApp(5L))).isFalse();
    }

    @Test
    void shouldDigest_typeWhitelist_channelShape_andTargets() {
        properties.setEnabled(true);
        properties.setMsgTypes(List.of("NOTICE"));

        // 类型白名单命中 + IN_APP 有定向目标
        assertThat(service.shouldDigest(inApp(5L))).isTrue();
        // 类型未命中白名单
        NotificationMessage otherType = new NotificationMessage(Channel.IN_APP, "t", "c", "SYSTEM",
                List.of(5L), null, null, null, null, null, null);
        assertThat(service.shouldDigest(otherType)).isFalse();
        // 广播（无 receiverIds）不聚合
        NotificationMessage broadcast = new NotificationMessage(Channel.IN_APP, "t", "c", "NOTICE",
                null, null, null, null, null, null, null);
        assertThat(service.shouldDigest(broadcast)).isFalse();
        // WEBHOOK 外部系统地址不聚合
        NotificationMessage webhook = new NotificationMessage(Channel.WEBHOOK, "t", "c", "NOTICE",
                null, null, null, "http://hook", null, null, null);
        assertThat(service.shouldDigest(webhook)).isFalse();
        // EMAIL 有收件地址可聚合
        NotificationMessage email = new NotificationMessage(Channel.EMAIL, "t", "c", "NOTICE",
                null, null, null, null, null, List.of("u@x.com"), null);
        assertThat(service.shouldDigest(email)).isTrue();
        // SMS 无手机号不聚合
        NotificationMessage sms = new NotificationMessage(Channel.SMS, "t", "c", "NOTICE",
                null, null, null, null, null, null, null);
        assertThat(service.shouldDigest(sms)).isFalse();
    }

    // ================================================================ enqueue 合并写入

    @Test
    void enqueue_notDigestible_returnsNotDigested() {
        properties.setEnabled(false);

        var result = service.enqueue(inApp(5L));

        assertThat(result.digested()).isFalse();
        assertThat(result.flushRows()).isEmpty();
        assertThat(service.enqueue(null).digested()).isFalse();
    }

    @Test
    void enqueue_newRowInsertsDraftDefaults_andBelowThreshold() {
        properties.setEnabled(true);
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(SysNotificationDigest.class), any()))
                    .thenReturn(null);

            var result = service.enqueue(inApp(5L));

            assertThat(result.digested()).isTrue();
            assertThat(result.flushRows()).isEmpty();
            ArgumentCaptor<SysNotificationDigest> captor = ArgumentCaptor.forClass(SysNotificationDigest.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), captor.capture()));
            SysNotificationDigest inserted = captor.getValue();
            assertThat(inserted.getUserId()).isEqualTo(5L);
            assertThat(inserted.getChannel()).isEqualTo("IN_APP");
            assertThat(inserted.getMsgType()).isEqualTo("NOTICE");
            assertThat(inserted.getItemCount()).isEqualTo(1);
            assertThat(inserted.getItemsJson()).contains("工单提醒");
            assertThat(inserted.getFirstAt()).isNotNull();
            assertThat(inserted.getLastAt()).isNotNull();
        }
    }

    @Test
    void enqueue_mergesIntoExisting_andFlushesRowAtThreshold() {
        properties.setEnabled(true);
        properties.setThreshold(2);
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            SysNotificationDigest existing = row(42L, 5L, "IN_APP", 1, "[\"旧条目\"]");
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(SysNotificationDigest.class), any()))
                    .thenReturn(existing);

            var result = service.enqueue(inApp(5L));

            assertThat(result.digested()).isTrue();
            // 合并后 item_count 达阈值（2）→ 随结果返回待刷新行（含更新后的计数）
            assertThat(result.flushRows()).hasSize(1);
            assertThat(result.flushRows().get(0).getId()).isEqualTo(42L);
            assertThat(result.flushRows().get(0).getItemCount()).isEqualTo(2);
            ArgumentCaptor<SysNotificationDigest> captor = ArgumentCaptor.forClass(SysNotificationDigest.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(42L), captor.capture()));
            SysNotificationDigest patch = captor.getValue();
            assertThat(patch.getItemCount()).isEqualTo(2);
            assertThat(patch.getItemsJson()).contains("旧条目").contains("工单提醒");
            assertThat(patch.getLastAt()).isNotNull();
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), any(), any()), never());
        }
    }

    @Test
    void enqueue_capsItemsAtMaxItems_keepingNewest() {
        properties.setEnabled(true);
        properties.setMaxItems(2);
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            SysNotificationDigest existing = row(42L, 5L, "IN_APP", 5,
                    "[\"最旧条目\",\"中间条目\"]");
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(SysNotificationDigest.class), any()))
                    .thenReturn(existing);

            service.enqueue(inApp(5L));

            ArgumentCaptor<SysNotificationDigest> captor = ArgumentCaptor.forClass(SysNotificationDigest.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(42L), captor.capture()));
            // items_json 保留最近 maxItems=2 条（丢弃最旧），item_count 仍为全量累加
            assertThat(captor.getValue().getItemsJson()).contains("中间条目").contains("工单提醒")
                    .doesNotContain("最旧条目");
            assertThat(captor.getValue().getItemCount()).isEqualTo(6);
        }
    }

    @Test
    void enqueue_emptyItem_keepsItemsJsonButStillCounts() {
        properties.setEnabled(true);
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            SysNotificationDigest existing = row(42L, 5L, "IN_APP", 1, "[\"旧条目\"]");
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(SysNotificationDigest.class), any()))
                    .thenReturn(existing);
            NotificationMessage blank = new NotificationMessage(Channel.IN_APP, null, null, "NOTICE",
                    List.of(5L), null, null, null, null, null, null);

            var result = service.enqueue(blank);

            assertThat(result.digested()).isTrue();
            ArgumentCaptor<SysNotificationDigest> captor = ArgumentCaptor.forClass(SysNotificationDigest.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(42L), captor.capture()));
            // 空条目不计入 items_json（保留原值），但 item_count 仍全量累加
            assertThat(captor.getValue().getItemsJson()).isEqualTo("[\"旧条目\"]");
            assertThat(captor.getValue().getItemCount()).isEqualTo(2);
        }
    }

    @Test
    void enqueue_emailWithExternalAddress_givesUpDigestEntirely() {
        properties.setEnabled(true);
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            when(preferenceService.fetchAddressUserIds(anyList(), eq(true)))
                    .thenReturn(Map.of("known@x.com", 11L));
            NotificationMessage email = new NotificationMessage(Channel.EMAIL, "t", "c", "NOTICE",
                    null, null, null, null, null, List.of("Known@X.com", "external@y.com"), null);

            var result = service.enqueue(email);

            // 全映射才聚合：任一地址无法归属注册用户即整体放弃（防部分投递丢消息）
            assertThat(result.digested()).isFalse();
            assertThat(result.flushRows()).isEmpty();
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), any(), any()), never());
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), any(), anyLong(), any()),
                    never());
        }
    }

    @Test
    void enqueue_emailAllMapped_insertsPerUser() {
        properties.setEnabled(true);
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            when(preferenceService.fetchAddressUserIds(anyList(), eq(true)))
                    .thenReturn(Map.of("a@x.com", 11L, "b@x.com", 12L));
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(SysNotificationDigest.class), any()))
                    .thenReturn(null);
            NotificationMessage email = new NotificationMessage(Channel.EMAIL, "月度提醒", "c", "NOTICE",
                    null, null, null, null, null, List.of("A@X.com", "b@x.com"), null);

            var result = service.enqueue(email);

            assertThat(result.digested()).isTrue();
            ArgumentCaptor<SysNotificationDigest> captor = ArgumentCaptor.forClass(SysNotificationDigest.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), captor.capture()),
                    org.mockito.Mockito.times(2));
            assertThat(captor.getAllValues()).extracting(SysNotificationDigest::getUserId)
                    .containsExactly(11L, 12L);
            assertThat(captor.getAllValues().get(0).getChannel()).isEqualTo("EMAIL");
        }
    }

    @Test
    void enqueue_dedupsReceiverIds_keepingOrder() {
        properties.setEnabled(true);
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(SysNotificationDigest.class), any()))
                    .thenReturn(null);

            service.enqueue(inApp(5L, 5L, 7L));

            ArgumentCaptor<SysNotificationDigest> captor = ArgumentCaptor.forClass(SysNotificationDigest.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), captor.capture()),
                    org.mockito.Mockito.times(2));
            assertThat(captor.getAllValues()).extracting(SysNotificationDigest::getUserId)
                    .containsExactly(5L, 7L);
        }
    }

    // ================================================================ findDue 兜底刷新

    @Test
    void findDue_returnsOldestFirstRows_passthrough() {
        properties.setMaxWaitMinutes(30);
        List<SysNotificationDigest> due = List.of(row(1L, 5L, "IN_APP", 3, null));
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchTop(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(SysNotificationDigest.class),
                    any(), eq(50), any()))
                    .thenReturn(due);

            assertThat(service.findDue(50)).isSameAs(due);
        }
    }

    // ================================================================ buildDigestMessage

    @Test
    void buildDigestMessage_inApp_rendersVarsFromRow() {
        SysNotificationDigest r = row(42L, 5L, "IN_APP", 3, "[\"条目一\",\"条目二\"]");

        NotificationMessage msg = service.buildDigestMessage(r);

        assertThat(msg).isNotNull();
        assertThat(msg.channel()).isEqualTo(Channel.IN_APP);
        assertThat(msg.msgType()).isEqualTo("DIGEST");
        assertThat(msg.receiverIds()).containsExactly(5L);
        // 标题/正文经模板渲染：count=3、items 含保留条目与「共N条」补偿
        assertThat(msg.title()).contains("3");
        assertThat(msg.content()).contains("1. 条目一").contains("2. 条目二").contains("共3条");
    }

    @Test
    void buildDigestMessage_email_looksUpAddressFreshly() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            SysNotificationDigest r = row(42L, 11L, "EMAIL", 1, "[\"条目\"]");
            SysUser user = new SysUser();
            user.setId(11L);
            user.setEmail("fresh@x.com");
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_USER), eq(SysUser.class), eq(11L)))
                    .thenReturn(user);

            NotificationMessage msg = service.buildDigestMessage(r);

            // EMAIL 地址投递时现查（聚合期间用户可能改地址，不沿用入队快照）
            assertThat(msg).isNotNull();
            assertThat(msg.channel()).isEqualTo(Channel.EMAIL);
            assertThat(msg.emails()).containsExactly("fresh@x.com");
            assertThat(msg.receiverIds()).isNull();

            // 用户已删 → null（调用方删行）
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_USER), eq(SysUser.class), eq(11L)))
                    .thenReturn(null);
            assertThat(service.buildDigestMessage(r)).isNull();

            // 邮箱缺失（无处可投）→ null
            user.setEmail(" ");
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_USER), eq(SysUser.class), eq(11L)))
                    .thenReturn(user);
            assertThat(service.buildDigestMessage(r)).isNull();
        }
    }

    @Test
    void buildDigestMessage_sms_usesMobile_andDefensiveBranches() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            SysNotificationDigest smsRow = row(42L, 11L, "SMS", 1, "[\"条目\"]");
            SysUser user = new SysUser();
            user.setId(11L);
            user.setMobile("13800000000");
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.SYS_USER), eq(SysUser.class), eq(11L)))
                    .thenReturn(user);

            NotificationMessage msg = service.buildDigestMessage(smsRow);
            assertThat(msg).isNotNull();
            assertThat(msg.channel()).isEqualTo(Channel.SMS);
            assertThat(msg.mobiles()).containsExactly("13800000000");

            // null 行 / null userId / 未知渠道 / 机器人渠道（防御性）→ null
            assertThat(service.buildDigestMessage(null)).isNull();
            assertThat(service.buildDigestMessage(row(1L, null, "IN_APP", 1, null))).isNull();
            assertThat(service.buildDigestMessage(row(1L, 5L, "PAGER", 1, null))).isNull();
            assertThat(service.buildDigestMessage(row(1L, 5L, "WEBHOOK", 1, null))).isNull();
        }
    }

    @Test
    void buildDigestMessage_corruptedItemsJson_stillBuildsWithItemCount() {
        SysNotificationDigest r = row(42L, 5L, "IN_APP", 7, "{corrupted");

        NotificationMessage msg = service.buildDigestMessage(r);

        // 损坏 items_json 按空列表处理，行仍按 item_count 刷新，不阻断投递
        assertThat(msg).isNotNull();
        assertThat(msg.title()).contains("7");
        assertThat(msg.content()).doesNotContain("1.");
    }

    // ================================================================ delete 一次性投递语义

    @Test
    void delete_physicalDelete_nullSafe() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            service.delete(null);
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), any(), anyLong(), anyBoolean()),
                    never());

            service.delete(7L);
            // 无逻辑删除列：物理删除（logical=false）
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class),
                    eq(SqlTables.SYS_NOTIFICATION_DIGEST), eq(7L), eq(false)));
        }
    }
}
