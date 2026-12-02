package com.acme.scaffold.im.conversation.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.im.conversation.domain.ConversationCreateRequest;
import com.acme.scaffold.im.conversation.domain.model.ImConversation;
import com.acme.scaffold.im.conversation.domain.model.ImConversationMember;
import com.acme.scaffold.im.message.domain.model.ImMessage;
import com.acme.scaffold.im.support.ImStatus;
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
 * 会话服务主链路回归：创建校验（类型/成员数/本人排除）与创建者 OWNER 入会、
 * 群成员增删（唯一键兼容的「复活已删除行」）、群主不可移除、群主退出交接
 * （按成员行 id 升序交接最早成员）、最后一名成员退群整体逻辑删除、
 * 删除级联（会话/成员/消息）。持久层经 mockStatic(SqlWriters)。
 */
class ImConversationServiceChainTest {

    private DSLContext dsl;
    private SecurityContextFacade security;
    private ImConversationService service;

    @BeforeEach
    void setUp() {
        dsl = mock(DSLContext.class);
        security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.of(new CurrentPrincipal(
                1L, "alice", "Alice", 7L, "admin-web", 1, Set.of(), Set.of())));
        service = new ImConversationService(dsl, security);
    }

    private static ConversationCreateRequest request(String type, String title, List<Long> peers) {
        ConversationCreateRequest req = new ConversationCreateRequest();
        req.setConversationType(type);
        req.setTitle(title);
        req.setMemberIds(peers);
        return req;
    }

    private static ImConversation conv(Long id, String type, Long ownerId) {
        ImConversation c = new ImConversation();
        c.setId(id);
        c.setConversationType(type);
        c.setOwnerId(ownerId);
        c.setStatus(ImStatus.STATUS_ACTIVE);
        return c;
    }

    private static ImConversationMember member(Long id, Long convId, Long userId,
                                               String role, Integer deleted) {
        ImConversationMember m = new ImConversationMember();
        m.setId(id);
        m.setConversationId(convId);
        m.setUserId(userId);
        m.setMemberRole(role);
        m.setStatus(ImStatus.STATUS_ACTIVE);
        m.setDeleted(deleted);
        return m;
    }

    // ------------------------------------------------------------------
    // 创建会话
    // ------------------------------------------------------------------

    @Test
    void createP2pShouldInsertConversationAndOwnerPlusPeer() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    any(ImConversation.class))).thenAnswer(inv -> {
                ImConversation c = inv.getArgument(2);
                c.setId(10L);
                return null;
            });

            service.createConversation(request("P2P", "不该有标题", List.of(2L)));

            // P2P 不落标题；创建者自动 OWNER 入会，对方 MEMBER
            ArgumentCaptor<ImConversation> convCaptor = ArgumentCaptor.forClass(ImConversation.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    convCaptor.capture()));
            assertEquals("P2P", convCaptor.getValue().getConversationType());
            assertEquals(null, convCaptor.getValue().getTitle());
            assertEquals(1L, convCaptor.getValue().getOwnerId());
            assertEquals(ImStatus.STATUS_ACTIVE, convCaptor.getValue().getStatus());

            ArgumentCaptor<ImConversationMember> memberCaptor =
                    ArgumentCaptor.forClass(ImConversationMember.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    memberCaptor.capture()), times(2));
            assertEquals(List.of(ImStatus.ROLE_OWNER, ImStatus.ROLE_MEMBER),
                    memberCaptor.getAllValues().stream()
                            .map(ImConversationMember::getMemberRole).toList());
            assertEquals(List.of(1L, 2L), memberCaptor.getAllValues().stream()
                    .map(ImConversationMember::getUserId).toList());
        }
    }

    @Test
    void createGroupShouldKeepTitleAndDeduplicateMemberIds() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    any(ImConversation.class))).thenAnswer(inv -> {
                ImConversation c = inv.getArgument(2);
                c.setId(11L);
                return null;
            });

            service.createConversation(request("GROUP", "项目群", List.of(2L, 2L, 3L)));

            ArgumentCaptor<ImConversation> convCaptor = ArgumentCaptor.forClass(ImConversation.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    convCaptor.capture()));
            assertEquals("项目群", convCaptor.getValue().getTitle());
            // memberIds 去重 + 创建者并入：共 3 名成员（1/2/3）
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    any(ImConversationMember.class)), times(3));
        }
    }

    @Test
    void createValidationShouldRejectInvalidTypeEmptyPeersP2pSizeAndSelf() {
        assertEquals("会话类型必须为 P2P 或 GROUP", assertThrows(BusinessException.class,
                () -> service.createConversation(request("CHAT", "x", List.of(2L)))).getMessage());
        assertEquals("会话成员不能为空", assertThrows(BusinessException.class,
                () -> service.createConversation(request("P2P", "x", List.of()))).getMessage());
        assertEquals("点对点会话仅支持 1 名对方成员", assertThrows(BusinessException.class,
                () -> service.createConversation(request("P2P", "x", List.of(2L, 3L)))).getMessage());
        assertEquals("会话成员不能包含创建者本人", assertThrows(BusinessException.class,
                () -> service.createConversation(request("GROUP", "x", List.of(1L)))).getMessage());
    }

    // ------------------------------------------------------------------
    // 群成员增删
    // ------------------------------------------------------------------

    @Test
    void addMemberShouldRejectP2pAndNonOwnerAndActiveMember() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L))).thenReturn(conv(10L, "P2P", 1L));

            assertEquals("仅群组会话支持该操作", assertThrows(BusinessException.class,
                    () -> service.addMember(10L, 5L)).getMessage());

            // 重置桩为群组会话
            org.mockito.Mockito.clearInvocations();
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L))).thenReturn(conv(10L, "GROUP", 1L));

            // fetchOne 命中 ACTIVE 成员行（deleted=0）→ 409 而非复活/新建
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any()))
                    .thenReturn(member(66L, 10L, 5L, ImStatus.ROLE_MEMBER, 0));
            assertEquals("该用户已是会话成员", assertThrows(BusinessException.class,
                    () -> service.addMember(10L, 5L)).getMessage());
        }
    }

    @Test
    void addMemberShouldReviveDeletedRowInsteadOfInsert() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L))).thenReturn(conv(10L, "GROUP", 1L));
            // 唯一键不区分逻辑删除：曾被移除的行 deleted=1 仍在，须复活而非新建
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any()))
                    .thenReturn(member(77L, 10L, 5L, ImStatus.ROLE_MEMBER, 1));

            service.addMember(10L, 5L);

            ArgumentCaptor<ImConversationMember> captor = ArgumentCaptor.forClass(ImConversationMember.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(77L), captor.capture()));
            assertEquals(0, captor.getValue().getDeleted());
            assertEquals(ImStatus.STATUS_ACTIVE, captor.getValue().getStatus());
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    any(ImConversationMember.class)), never());
        }
    }

    @Test
    void addMemberShouldInsertWhenNoPriorRow() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L))).thenReturn(conv(10L, "GROUP", 1L));
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any())).thenReturn(null);

            service.addMember(10L, 5L);

            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    any(ImConversationMember.class)));
        }
    }

    @Test
    void removeMemberShouldProtectOwnerAndRequireExistence() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L))).thenReturn(conv(10L, "GROUP", 1L));
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any()))
                    .thenReturn(member(88L, 10L, 1L, ImStatus.ROLE_OWNER, 0));

            // 群主不可被移除
            assertEquals("群主不可被移除", assertThrows(BusinessException.class,
                    () -> service.removeMember(10L, 1L)).getMessage());

            org.mockito.Mockito.clearInvocations();
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any())).thenReturn(null);
            // 成员不存在
            assertEquals("成员不存在", assertThrows(BusinessException.class,
                    () -> service.removeMember(10L, 9L)).getMessage());
        }
    }

    @Test
    void ownerShouldRemoveOtherMemberLogically() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L))).thenReturn(conv(10L, "GROUP", 1L));
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any()))
                    .thenReturn(member(88L, 10L, 2L, ImStatus.ROLE_MEMBER, 0));

            service.removeMember(10L, 2L);

            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(88L), eq(true)));
        }
    }

    // ------------------------------------------------------------------
    // 退出与删除
    // ------------------------------------------------------------------

    @Test
    void quitAsLastMemberShouldDeleteWholeConversation() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L))).thenReturn(conv(10L, "GROUP", 1L));
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any()))
                    .thenReturn(member(88L, 10L, 1L, ImStatus.ROLE_OWNER, 0));
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    any())).thenReturn(1L);
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any())).thenReturn(List.of());
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                    eq(ImMessage.class), any())).thenReturn(List.of());

            service.quitConversation(10L);

            // 最后一名成员退群：整体逻辑删除（会话 + 成员 + 消息）
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(10L), eq(true)));
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                    any(Long.class), eq(true)), times(0));
        }
    }

    @Test
    void ownerQuitShouldTransferToEarliestRemainingMember() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L)))
                    .thenReturn(conv(10L, "GROUP", 1L));
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any()))
                    .thenReturn(member(88L, 10L, 1L, ImStatus.ROLE_OWNER, 0));
            writers.when(() -> SqlWriters.count(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    any())).thenReturn(3L);
            // 群主退出走 5 参重载（Condition + OrderField 变长）：交接对象按成员行 id 升序取「最早剩余成员」
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any(), any()))
                    .thenReturn(List.of(member(90L, 10L, 3L, ImStatus.ROLE_MEMBER, 0),
                            member(89L, 10L, 2L, ImStatus.ROLE_MEMBER, 0)));

            service.quitConversation(10L);

            // 群主转交给行 id 最小的成员（90 → user 3），会话 ownerId 同步更新
            ArgumentCaptor<ImConversationMember> memberCaptor =
                    ArgumentCaptor.forClass(ImConversationMember.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(90L), memberCaptor.capture()));
            assertEquals(ImStatus.ROLE_OWNER, memberCaptor.getValue().getMemberRole());
            ArgumentCaptor<ImConversation> convCaptor = ArgumentCaptor.forClass(ImConversation.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(10L), convCaptor.capture()));
            assertEquals(3L, convCaptor.getValue().getOwnerId());
            // 退出者自身逻辑删除
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(88L), eq(true)));
        }
    }

    @Test
    void quitWithoutMembershipShouldBeForbidden() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L))).thenReturn(conv(10L, "GROUP", 1L));
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any())).thenReturn(null);

            assertEquals("您不是会话成员", assertThrows(BusinessException.class,
                    () -> service.quitConversation(10L)).getMessage());
        }
    }

    @Test
    void deleteConversationShouldBeOwnerOnlyAndCascade() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L))).thenReturn(conv(10L, "GROUP", 2L));

            // 非群主拒绝
            assertEquals("仅群主可执行该操作", assertThrows(BusinessException.class,
                    () -> service.deleteConversation(10L)).getMessage());

            org.mockito.Mockito.clearInvocations();
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(ImConversation.class), eq(10L))).thenReturn(conv(10L, "GROUP", 1L));
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(ImConversationMember.class), any()))
                    .thenReturn(List.of(member(88L, 10L, 1L, ImStatus.ROLE_OWNER, 0)));
            ImMessage first = new ImMessage();
            first.setId(100L);
            ImMessage second = new ImMessage();
            second.setId(101L);
            writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                    eq(ImMessage.class), any()))
                    .thenReturn(List.of(first, second));

            service.deleteConversation(10L);

            // 级联逻辑删除：会话 + 全部成员 + 全部消息
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                    eq(10L), eq(true)));
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                    eq(88L), eq(true)));
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                    any(Long.class), eq(true)), times(2));
        }
    }
}
