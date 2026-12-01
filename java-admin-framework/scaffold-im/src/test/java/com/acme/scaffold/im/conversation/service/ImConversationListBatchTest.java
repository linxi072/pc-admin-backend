package com.acme.scaffold.im.conversation.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.im.conversation.domain.ConversationView;
import com.acme.scaffold.im.conversation.domain.model.ImConversation;
import com.acme.scaffold.im.conversation.domain.model.ImConversationMember;
import com.acme.scaffold.im.message.domain.model.ImMessage;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.Field;
import com.acme.scaffold.mybatis.dsl.Record2;
import com.acme.scaffold.mybatis.dsl.Result;
import com.acme.scaffold.mybatis.dsl.SqlStatement;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * 会话列表批量预载回归：listMyConversations 以固定 5 条 SQL（我的成员、会话、全体成员、
 * 最近消息聚合、未读分组计数）替代逐会话 4 次子查询的 N+1 形态；视图装配结果
 * （成员、未读、最近消息预览、排序）与单会话路径口径一致。
 */
class ImConversationListBatchTest {

    private static final long USER_ID = 7L;

    private ImConversationService service;
    private MockedStatic<SqlWriters> writers;
    private DSLContext dsl;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        dsl = mock(DSLContext.class);
        SecurityContextFacade security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.of(new CurrentPrincipal(
                USER_ID, "alice", "Alice", 1L, "web", 0, Set.of(), Set.of())));
        service = new ImConversationService(dsl, security);
        writers = mockStatic(SqlWriters.class);
        // 未打桩的 notDeleted 返回 null 会引发 NPE（.and() 链式调用），统一桩为恒真条件
        writers.when(() -> SqlWriters.notDeleted(any()))
                .thenAnswer(inv -> com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
    }

    @AfterEach
    void tearDown() {
        writers.close();
    }

    private static ImConversationMember member(long convId, long userId, Long lastReadId) {
        ImConversationMember m = new ImConversationMember();
        m.setConversationId(convId);
        m.setUserId(userId);
        m.setLastReadMessageId(lastReadId);
        return m;
    }

    private static ImConversation conversation(long id, LocalDateTime createdAt) {
        ImConversation c = new ImConversation();
        c.setId(id);
        c.setConversationType("GROUP");
        c.setTitle("会话" + id);
        c.setOwnerId(USER_ID);
        c.setDeleted(0);
        c.setCreatedAt(createdAt);
        return c;
    }

    private static ImMessage message(long id, long convId, String content, LocalDateTime at) {
        ImMessage m = new ImMessage();
        m.setId(id);
        m.setConversationId(convId);
        m.setContent(content);
        m.setCreatedAt(at);
        return m;
    }

    private static Record2<Long, Integer> row(Object v1, Object v2) {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("conversation_id", v1);
        raw.put("agg", v2);
        return new Record2<>(raw, List.of("conversation_id", "agg"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void listShouldAssembleViaBatchedQueries() {
        ImConversationMember my1 = member(1L, USER_ID, 90L);
        ImConversationMember my2 = member(2L, USER_ID, null);
        List<ImConversationMember> myMembers = List.of(my1, my2);
        List<ImConversation> convs = List.of(
                conversation(1L, LocalDateTime.of(2026, 12, 1, 9, 0)),
                conversation(2L, LocalDateTime.of(2026, 12, 1, 8, 0)));
        List<ImConversationMember> allMembers = List.of(
                member(1L, USER_ID, 90L), member(1L, 8L, null), member(2L, USER_ID, null));
        List<ImMessage> lastMsgs = List.of(
                message(100L, 1L, "最新消息A", LocalDateTime.of(2026, 12, 1, 10, 0)),
                message(50L, 2L, "最新消息B", LocalDateTime.of(2026, 12, 1, 11, 0)));

        // fetchList 依调用顺序打桩：①我的成员 ②会话 ③全体成员 ④最近消息
        writers.when(() -> SqlWriters.fetchList(any(), eq(SqlTables.IM_CONVERSATION_MEMBER),
                        eq(ImConversationMember.class), any()))
                .thenReturn(myMembers, allMembers);
        writers.when(() -> SqlWriters.fetchList(any(), eq(SqlTables.IM_CONVERSATION),
                        eq(ImConversation.class), any()))
                .thenReturn(convs);
        writers.when(() -> SqlWriters.fetchList(any(), eq(SqlTables.IM_MESSAGE),
                        eq(ImMessage.class), any()))
                .thenReturn(lastMsgs);

        // 两条 raw 聚合查询：①最近消息 max(id) 分组 ②未读分组计数
        SqlStatement<Record2<Long, Integer>> stmtMax = mock(SqlStatement.class, RETURNS_SELF);
        when(stmtMax.fetch()).thenReturn(new Result<>(List.of(row(1L, 100), row(2L, 50))));
        SqlStatement<Record2<Long, Integer>> stmtUnread = mock(SqlStatement.class, RETURNS_SELF);
        when(stmtUnread.fetch()).thenReturn(new Result<>(List.of(row(1L, 3))));
        when(dsl.select(any(Field.class), any(Field.class))).thenReturn(stmtMax, stmtUnread);

        List<ConversationView> views = service.listMyConversations();

        assertEquals(2, views.size());
        // 排序：按最近消息时间倒序 → 会话 2（11:00）在前
        assertEquals(2L, views.get(0).getId());
        assertEquals("最新消息B", views.get(0).getLastMessagePreview());
        assertEquals(0L, views.get(0).getUnreadCount(), "无已读游标且分组计数未命中 → 未读为 0");
        assertEquals(1L, views.get(1).getId());
        assertEquals("最新消息A", views.get(1).getLastMessagePreview());
        assertEquals(3L, views.get(1).getUnreadCount(), "会话 1 分组计数 3 → 未读 3");
        assertEquals(List.of(7L, 8L), views.get(1).getMemberIds());
        assertEquals(2, views.get(1).getMemberCount());

        // 查询数恒定：4 次 fetchList（批量）+ 2 次 raw 聚合，与会话数无关
        verify(dsl, org.mockito.Mockito.times(2)).select(any(Field.class), any(Field.class));
    }

    @Test
    void listShouldReturnEmptyWhenNoMemberships() {
        writers.when(() -> SqlWriters.fetchList(any(), eq(SqlTables.IM_CONVERSATION_MEMBER),
                        eq(ImConversationMember.class), any()))
                .thenReturn(List.of());

        List<ConversationView> views = service.listMyConversations();

        assertNotNull(views);
        assertEquals(0, views.size());
    }
}
