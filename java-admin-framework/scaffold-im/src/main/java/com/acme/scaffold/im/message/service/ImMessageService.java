package com.acme.scaffold.im.message.service;

import com.acme.scaffold.common.api.domain.PageQuery;
import com.acme.scaffold.common.api.domain.PageResult;
import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.event.EventPublisher;
import com.acme.scaffold.common.event.domain.ImMessageRecalledEvent;
import com.acme.scaffold.common.event.domain.ImMessageSentEvent;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.im.conversation.domain.model.ImConversation;
import com.acme.scaffold.im.conversation.domain.model.ImConversationMember;
import com.acme.scaffold.im.message.domain.model.ImMessage;
import com.acme.scaffold.im.message.domain.MessageSendRequest;
import com.acme.scaffold.im.message.domain.MessageView;
import com.acme.scaffold.im.support.ImRules;
import com.acme.scaffold.im.support.ImStatus;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 消息服务：发送、分页查询、撤回、已读回执（标记已读 + 未读总数）。
 *
 * <p>发送落库后经 R2 事件总线发布 {@link ImMessageSentEvent}（解耦实时推送，realtime 订阅后
 * 经 WebSocket 投递给接收方，im 不直连推送通道）。已读回执由成员 last_read_message_id 驱动。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImMessageService {

    private static final SqlTables.TableRef CONVERSATION = SqlTables.IM_CONVERSATION;
    private static final SqlTables.TableRef MEMBER = SqlTables.IM_CONVERSATION_MEMBER;
    private static final SqlTables.TableRef MESSAGE = SqlTables.IM_MESSAGE;

    /** 内容预览截断长度（口径由 {@link ImRules#PREVIEW_MAX} 单点定义）。 */
    private static final int PREVIEW_MAX = ImRules.PREVIEW_MAX;

    private final DSLContext dsl;
    private final SecurityContextFacade securityContextFacade;
    private final EventPublisher eventPublisher;

    /** 发送消息：须为会话成员；落库后发布 ImMessageSentEvent（接收方不含发送者本人）。 */
    @Transactional
    public Long send(MessageSendRequest req) {
        Long senderId = currentUserId();
        String operator = currentOperator();
        ImConversation conv = requireConversation(req.getConversationId());
        if (!ImStatus.STATUS_ACTIVE.equals(conv.getStatus())) {
            throw BusinessException.badRequest("会话已不可用");
        }
        requireMember(req.getConversationId(), senderId);
        String content = req.getContent();
        if (content == null || content.isBlank()) {
            throw BusinessException.badRequest("消息内容不能为空");
        }
        // 回复目标校验：须存在、属于同一会话且未撤回——防止伪造跨会话/悬空引用破坏消息域一致性
        if (req.getReplyToId() != null) {
            ImMessage reply = SqlWriters.fetchById(dsl, MESSAGE, ImMessage.class, req.getReplyToId());
            List<String> replyErrs = ImRules.validateReplyTarget(req.getReplyToId(),
                    reply == null ? null : reply.getConversationId(),
                    reply == null ? null : reply.getStatus(),
                    req.getConversationId());
            if (!replyErrs.isEmpty()) {
                throw BusinessException.badRequest(String.join("; ", replyErrs));
            }
        }
        ImMessage msg = new ImMessage();
        msg.setConversationId(req.getConversationId());
        msg.setSenderId(senderId);
        msg.setContent(content);
        msg.setMsgType(ImRules.normalizeMsgType(req.getMsgType()));
        msg.setStatus(ImStatus.MSG_STATUS_SENT);
        msg.setReplyToId(req.getReplyToId());
        msg.setCreatedBy(operator);
        msg.setUpdatedBy(operator);
        SqlWriters.insert(dsl, MESSAGE, msg);
        Long messageId = msg.getId();

        List<ImConversationMember> receivers = SqlWriters.fetchList(dsl, MEMBER, ImConversationMember.class,
                MEMBER.field("conversation_id", Long.class).eq(req.getConversationId())
                        .and(SqlWriters.notDeleted(MEMBER))
                        .and(MEMBER.field("status", String.class).eq(ImStatus.STATUS_ACTIVE))
                        .and(MEMBER.field("user_id", Long.class).ne(senderId)));
        List<Long> receiverIds = receivers.stream().map(ImConversationMember::getUserId).toList();

        String preview = ImRules.preview(content, PREVIEW_MAX);
        eventPublisher.publish(new ImMessageSentEvent(conv.getTenantId(), "im", req.getConversationId(),
                messageId, senderId, receiverIds, conv.getConversationType(), preview));
        log.info("消息已发送 messageId={} conversationId={} senderId={} receiverCount={}",
                messageId, req.getConversationId(), senderId, receiverIds.size());
        return messageId;
    }

    /** 会话消息分页（时间正序，聊天场景自顶向下）。须为成员。 */
    @Transactional(readOnly = true)
    public PageResult<MessageView> listMessages(Long conversationId, int page, int size) {
        requireMember(conversationId, currentUserId());
        Condition cond = MESSAGE.field("conversation_id", Long.class).eq(conversationId)
                .and(SqlWriters.notDeleted(MESSAGE));
        PageQuery q = PageQuery.of(page, size, null, null);
        var raw = SqlWriters.page(dsl, MESSAGE, ImMessage.class, cond, q,
                MESSAGE.field("created_at", LocalDateTime.class).asc(),
                MESSAGE.field("id", Long.class).asc());
        List<MessageView> views = raw.records().stream().map(this::toView).toList();
        return PageResult.of(raw.page(), raw.size(), raw.total(), views);
    }

    /** 消息详情（须为会话成员）。 */
    @Transactional(readOnly = true)
    public MessageView getById(Long id) {
        ImMessage msg = SqlWriters.fetchById(dsl, MESSAGE, ImMessage.class, id);
        if (msg == null) {
            throw BusinessException.of(CommonErrorCode.NOT_FOUND, "消息不存在: " + id);
        }
        requireMember(msg.getConversationId(), currentUserId());
        return toView(msg);
    }

    /** 撤回消息：仅本人、仅 SENT 态可撤回，撤回后正文清空并发布撤回事件（实时置灰回收）。 */
    @Transactional
    public void recall(Long id) {
        Long userId = currentUserId();
        ImMessage msg = SqlWriters.fetchById(dsl, MESSAGE, ImMessage.class, id);
        if (msg == null) {
            throw BusinessException.of(CommonErrorCode.NOT_FOUND, "消息不存在: " + id);
        }
        if (!msg.getSenderId().equals(userId)) {
            throw BusinessException.of(CommonErrorCode.FORBIDDEN, "仅可撤回本人发送的消息");
        }
        if (ImStatus.MSG_STATUS_RECALLED.equals(msg.getStatus())) {
            throw BusinessException.badRequest("消息已撤回");
        }
        msg.setStatus(ImStatus.MSG_STATUS_RECALLED);
        msg.setContent(null);
        msg.setUpdatedBy(currentOperator());
        SqlWriters.updateByIdWithNulls(dsl, MESSAGE, id, msg, Set.of("content"));

        // 撤回实时回收：通知会话全体 ACTIVE 成员（含发送者本人——多端登录场景下其他端
        // 也需即时置灰，重复置灰幂等无害），经 realtime 订阅推送 IM_RECALL
        ImConversation conv = requireConversation(msg.getConversationId());
        List<Long> memberIds = SqlWriters.fetchList(dsl, MEMBER, ImConversationMember.class,
                MEMBER.field("conversation_id", Long.class).eq(msg.getConversationId())
                        .and(SqlWriters.notDeleted(MEMBER))
                        .and(MEMBER.field("status", String.class).eq(ImStatus.STATUS_ACTIVE)))
                .stream().map(ImConversationMember::getUserId).toList();
        eventPublisher.publish(new ImMessageRecalledEvent(conv.getTenantId(), "im",
                msg.getConversationId(), id, userId, memberIds));
        log.info("消息已撤回并发布回收事件 messageId={} conversationId={} memberCount={}",
                id, msg.getConversationId(), memberIds.size());
    }

    /** 标记会话已读（当前用户）：把已读游标推进到会话内最大消息 id，且只前进不回退。 */
    @Transactional
    public void markRead(Long conversationId) {
        Long userId = currentUserId();
        requireMember(conversationId, userId);
        Long maxId = dsl.select(DSL.max(MESSAGE.field("id", Long.class)))
                .from(MESSAGE.table())
                .where(MESSAGE.field("conversation_id", Long.class).eq(conversationId)
                        .and(SqlWriters.notDeleted(MESSAGE)))
                .fetchOne(0, Long.class);
        ImConversationMember member = fetchMember(conversationId, userId);
        if (maxId == null) {
            // 会话内已无消息（全部撤回/删除）：保留既有游标，不能把它清空成 null，
            // 否则历史已读状态会回退，旧消息重新变成未读。
            return;
        }
        // 重复标记已读或游标已超过当前最大消息 id：幂等返回，不回退。
        if (!ImRules.shouldAdvanceReadCursor(member.getLastReadMessageId(), maxId)) {
            return;
        }
        member.setLastReadMessageId(maxId);
        member.setUpdatedAt(LocalDateTime.now());
        SqlWriters.updateById(dsl, MEMBER, member.getId(), member);
    }

    /** 当前用户在所有会话中的未读消息总数。 */
    @Transactional(readOnly = true)
    public long unreadCount() {
        Long userId = currentUserId();
        List<ImConversationMember> myMembers = SqlWriters.fetchList(dsl, MEMBER, ImConversationMember.class,
                MEMBER.field("user_id", Long.class).eq(userId)
                        .and(SqlWriters.notDeleted(MEMBER))
                        .and(MEMBER.field("status", String.class).eq(ImStatus.STATUS_ACTIVE)));
        long total = 0;
        for (ImConversationMember m : myMembers) {
            total += computeUnread(m.getConversationId(), userId, m.getLastReadMessageId());
        }
        return total;
    }

    // ---------------- 内部辅助 ----------------

    long computeUnread(Long conversationId, Long userId, Long lastReadId) {
        Condition cond = MESSAGE.field("conversation_id", Long.class).eq(conversationId)
                .and(SqlWriters.notDeleted(MESSAGE))
                .and(MESSAGE.field("sender_id", Long.class).ne(userId))
                // 与 ImConversationService 口径一致：已撤回消息不计入未读总数
                .and(MESSAGE.field("status", String.class).ne(ImStatus.MSG_STATUS_RECALLED));
        if (lastReadId != null) {
            cond = cond.and(MESSAGE.field("id", Long.class).gt(lastReadId));
        }
        return SqlWriters.count(dsl, MESSAGE, cond);
    }

    private MessageView toView(ImMessage m) {
        MessageView v = new MessageView();
        v.setId(m.getId());
        v.setConversationId(m.getConversationId());
        v.setSenderId(m.getSenderId());
        v.setContent(m.getContent());
        v.setMsgType(m.getMsgType());
        v.setStatus(m.getStatus());
        v.setReplyToId(m.getReplyToId());
        v.setCreatedAt(m.getCreatedAt());
        v.setUpdatedAt(m.getUpdatedAt());
        return v;
    }

    private ImConversation requireConversation(Long conversationId) {
        ImConversation conv = SqlWriters.fetchById(dsl, CONVERSATION, ImConversation.class, conversationId);
        if (conv == null) {
            throw BusinessException.of(CommonErrorCode.NOT_FOUND, "会话不存在: " + conversationId);
        }
        return conv;
    }

    private void requireMember(Long conversationId, Long userId) {
        if (fetchMember(conversationId, userId) == null) {
            throw BusinessException.of(CommonErrorCode.FORBIDDEN, "您不是该会话成员");
        }
    }

    private ImConversationMember fetchMember(Long conversationId, Long userId) {
        // 仅 ACTIVE 成员参与会话活动（与接收方查询/未读计数/会话列表同口径；
        // LEFT 是退出的状态标记，即使行未逻辑删除也不得收发/阅读/标记已读）
        return SqlWriters.fetchOne(dsl, MEMBER, ImConversationMember.class,
                MEMBER.field("conversation_id", Long.class).eq(conversationId)
                        .and(MEMBER.field("user_id", Long.class).eq(userId))
                        .and(SqlWriters.notDeleted(MEMBER))
                        .and(MEMBER.field("status", String.class).eq(ImStatus.STATUS_ACTIVE)));
    }

    private Long currentUserId() {
        return securityContextFacade.getCurrentPrincipal()
                .map(CurrentPrincipal::userId)
                .orElse(0L);
    }

    private String currentOperator() {
        return securityContextFacade.getCurrentPrincipal()
                .map(p -> p.displayName() != null ? p.displayName() : p.username())
                .orElse("system");
    }
}
