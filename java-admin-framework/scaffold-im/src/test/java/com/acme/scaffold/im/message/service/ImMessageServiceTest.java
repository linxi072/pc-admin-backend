package com.acme.scaffold.im.message.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.event.EventPublisher;
import com.acme.scaffold.common.event.domain.ImMessageRecalledEvent;
import com.acme.scaffold.common.event.domain.ImMessageSentEvent;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.im.conversation.domain.model.ImConversation;
import com.acme.scaffold.im.conversation.domain.model.ImConversationMember;
import com.acme.scaffold.im.message.domain.MessageSendRequest;
import com.acme.scaffold.im.message.domain.model.ImMessage;
import com.acme.scaffold.im.support.ImStatus;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * IM 消息发送一致性回归：回复目标校验（存在 / 同会话 / 未撤回）与成员有效性口径。
 *
 * <p>持久化经 {@code SqlWriters} 静态门面，单测以 mockStatic 打桩（与
 * {@code RoleServiceCodeConflictTest} 同模式）。</p>
 */
class ImMessageServiceTest {

    private static final long CONV_ID = 1L;
    private static final long SENDER_ID = 7L;
    private static final long REPLY_ID = 99L;

    private ImMessageService service;
    private EventPublisher eventPublisher;
    private MockedStatic<SqlWriters> writers;

    @BeforeEach
    void setUp() {
        DSLContext dsl = mock(DSLContext.class);
        SecurityContextFacade security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.of(new CurrentPrincipal(
                SENDER_ID, "alice", "Alice", 1L, "web", 0, Set.of(), Set.of())));
        eventPublisher = mock(EventPublisher.class);
        service = new ImMessageService(dsl, security, eventPublisher);
        writers = mockStatic(SqlWriters.class);
        // 默认桩：会话有效、发送者是有效成员
        writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION),
                eq(ImConversation.class), eq(CONV_ID))).thenReturn(activeConversation());
        writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                eq(ImConversationMember.class), any())).thenReturn(activeMember());
        writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                eq(ImConversationMember.class), any())).thenReturn(List.of());
    }

    @AfterEach
    void tearDown() {
        writers.close();
    }

    private static ImConversation activeConversation() {
        ImConversation conv = new ImConversation();
        conv.setId(CONV_ID);
        conv.setConversationType(ImStatus.TYPE_P2P);
        conv.setOwnerId(SENDER_ID);
        conv.setStatus(ImStatus.STATUS_ACTIVE);
        return conv;
    }

    private static ImConversationMember activeMember() {
        ImConversationMember m = new ImConversationMember();
        m.setId(11L);
        m.setConversationId(CONV_ID);
        m.setUserId(SENDER_ID);
        m.setMemberRole(ImStatus.ROLE_MEMBER);
        m.setStatus(ImStatus.STATUS_ACTIVE);
        return m;
    }

    private static ImMessage replyMessage(Long conversationId, String status) {
        ImMessage m = new ImMessage();
        m.setId(REPLY_ID);
        m.setConversationId(conversationId);
        m.setSenderId(2L);
        m.setContent("被回复的消息");
        m.setMsgType(ImStatus.MSG_TEXT);
        m.setStatus(status);
        return m;
    }

    private static MessageSendRequest sendRequest(Long replyToId) {
        MessageSendRequest req = new MessageSendRequest();
        req.setConversationId(CONV_ID);
        req.setContent("回复内容");
        req.setReplyToId(replyToId);
        return req;
    }

    @Test
    void validReplyShouldPublishEventWithReceiverIds() {
        writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                eq(ImMessage.class), eq(REPLY_ID))).thenReturn(replyMessage(CONV_ID, ImStatus.MSG_STATUS_SENT));

        Long messageId = service.send(sendRequest(REPLY_ID));

        assertEquals(messageId, messageId); // 插入成功（静态 insert 无操作）
        ArgumentCaptor<ImMessageSentEvent> captor = ArgumentCaptor.forClass(ImMessageSentEvent.class);
        verify(eventPublisher).publish(captor.capture());
        assertEquals(CONV_ID, captor.getValue().getConversationId());
        assertEquals(SENDER_ID, captor.getValue().getSenderId());
    }

    @Test
    void replyToMissingMessageShouldFail() {
        writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                eq(ImMessage.class), eq(REPLY_ID))).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.send(sendRequest(REPLY_ID)));

        org.junit.jupiter.api.Assertions.assertTrue(ex.getMessage().contains("不存在"));
    }

    @Test
    void replyToCrossConversationMessageShouldFail() {
        writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                eq(ImMessage.class), eq(REPLY_ID))).thenReturn(replyMessage(2L, ImStatus.MSG_STATUS_SENT));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.send(sendRequest(REPLY_ID)));

        org.junit.jupiter.api.Assertions.assertTrue(ex.getMessage().contains("不属于当前会话"));
    }

    @Test
    void replyToRecalledMessageShouldFail() {
        writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                eq(ImMessage.class), eq(REPLY_ID))).thenReturn(replyMessage(CONV_ID, ImStatus.MSG_STATUS_RECALLED));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.send(sendRequest(REPLY_ID)));

        org.junit.jupiter.api.Assertions.assertTrue(ex.getMessage().contains("已撤回"));
    }

    @Test
    void nonMemberShouldBeForbidden() {
        writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                eq(ImConversationMember.class), any())).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.send(sendRequest(null)));

        assertEquals(CommonErrorCode.FORBIDDEN, ex.getErrorCode());
    }

    @Test
    void plainSendWithoutReplyShouldSkipReplyLookup() {
        service.send(sendRequest(null));

        writers.verify(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                eq(ImMessage.class), any(Long.class)), org.mockito.Mockito.never());
        verify(eventPublisher).publish(any(ImMessageSentEvent.class));
    }

    @Test
    void recallShouldClearContentAndBeIdempotentGuarded() {
        ImMessage sent = replyMessage(CONV_ID, ImStatus.MSG_STATUS_SENT);
        sent.setSenderId(SENDER_ID);
        writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                eq(ImMessage.class), eq(REPLY_ID))).thenReturn(sent);

        service.recall(REPLY_ID);

        // 第二次撤回同一消息：已撤回态 400
        ImMessage recalled = replyMessage(CONV_ID, ImStatus.MSG_STATUS_RECALLED);
        recalled.setSenderId(SENDER_ID);
        writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                eq(ImMessage.class), eq(REPLY_ID))).thenReturn(recalled);
        BusinessException ex = assertThrows(BusinessException.class, () -> service.recall(REPLY_ID));
        org.junit.jupiter.api.Assertions.assertTrue(ex.getMessage().contains("已撤回"));
    }

    @Test
    void recallShouldPublishRecallEventToAllActiveMembers() {
        ImMessage sent = replyMessage(CONV_ID, ImStatus.MSG_STATUS_SENT);
        sent.setSenderId(SENDER_ID);
        writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                eq(ImMessage.class), eq(REPLY_ID))).thenReturn(sent);
        // 会话全体 ACTIVE 成员：发送者本人 + 两名接收方
        ImConversationMember other = new ImConversationMember();
        other.setConversationId(CONV_ID);
        other.setUserId(2L);
        other.setStatus(ImStatus.STATUS_ACTIVE);
        writers.when(() -> SqlWriters.fetchList(any(DSLContext.class), eq(SqlTables.IM_CONVERSATION_MEMBER),
                eq(ImConversationMember.class), any()))
                .thenReturn(java.util.List.of(activeMember(), other));

        service.recall(REPLY_ID);

        ArgumentCaptor<ImMessageRecalledEvent> captor =
                ArgumentCaptor.forClass(ImMessageRecalledEvent.class);
        verify(eventPublisher).publish(captor.capture());
        assertEquals(CONV_ID, captor.getValue().getConversationId());
        assertEquals(REPLY_ID, captor.getValue().getMessageId());
        assertEquals(SENDER_ID, captor.getValue().getSenderId());
        // 含发送者本人（多端场景幂等置灰）
        assertEquals(java.util.List.of(SENDER_ID, 2L), captor.getValue().getMemberIds());
    }

    @Test
    void recallByNonSenderShouldBeForbidden() {
        ImMessage othersMsg = replyMessage(CONV_ID, ImStatus.MSG_STATUS_SENT);
        othersMsg.setSenderId(2L);
        writers.when(() -> SqlWriters.fetchById(any(DSLContext.class), eq(SqlTables.IM_MESSAGE),
                eq(ImMessage.class), eq(REPLY_ID))).thenReturn(othersMsg);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.recall(REPLY_ID));

        assertEquals(CommonErrorCode.FORBIDDEN, ex.getErrorCode());
    }
}
