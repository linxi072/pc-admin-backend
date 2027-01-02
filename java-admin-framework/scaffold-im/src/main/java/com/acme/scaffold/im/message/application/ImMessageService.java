package com.acme.scaffold.im.message.application;

import com.acme.scaffold.common.api.dto.PageQuery;
import com.acme.scaffold.common.api.dto.PageResult;
import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.event.DomainEvent;
import com.acme.scaffold.common.event.EventPublisher;
import com.acme.scaffold.common.event.domain.ImMessageSentEvent;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.im.conversation.domain.model.ImConversationDO;
import com.acme.scaffold.im.conversation.domain.model.ImConversationMemberDO;
import com.acme.scaffold.im.message.domain.model.ImMessageDO;
import com.acme.scaffold.im.message.dto.MessageSendRequest;
import com.acme.scaffold.im.message.dto.MessageView;
import com.acme.scaffold.im.support.ImStatus;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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

    /** 内容预览截断长度（实时推送气泡与通知摘要用）。 */
    private static final int PREVIEW_MAX = 50;

    /** 未读总数允许覆盖的会话成员上限与单批 SQL 分片大小，防止无界物化与超长 IN。 */
    private static final int UNREAD_MEMBER_LIMIT = 2000;
    private static final int UNREAD_CHUNK = 200;

    /** 用户可发送的消息类型白名单（SYSTEM 仅由服务端生成，禁止客户端伪造）。 */
    private static final Set<String> SENDABLE_MSG_TYPES = Set.of(
            ImStatus.MSG_TEXT, ImStatus.MSG_IMAGE, ImStatus.MSG_FILE);

    private final DSLContext dsl;
    private final SecurityContextFacade securityContextFacade;
    private final EventPublisher eventPublisher;

    /** 发送消息：须为会话成员；落库后发布 ImMessageSentEvent（接收方不含发送者本人）。 */
    @Transactional
    public Long send(MessageSendRequest req) {
        Long senderId = currentUserId();
        String operator = currentOperator();
        ImConversationDO conv = requireConversation(req.getConversationId());
        if (!ImStatus.STATUS_ACTIVE.equals(conv.getStatus())) {
            throw BusinessException.badRequest("会话已不可用");
        }
        requireMember(req.getConversationId(), senderId);
        String content = req.getContent();
        if (content == null || content.isBlank()) {
            throw BusinessException.badRequest("消息内容不能为空");
        }
        String msgType = req.getMsgType() == null || req.getMsgType().isBlank()
                ? ImStatus.MSG_TEXT : req.getMsgType().trim().toUpperCase(java.util.Locale.ROOT);
        if (!SENDABLE_MSG_TYPES.contains(msgType)) {
            throw BusinessException.badRequest("不支持的消息类型: " + req.getMsgType());
        }
        ImMessageDO msg = new ImMessageDO();
        msg.setConversationId(req.getConversationId());
        msg.setSenderId(senderId);
        msg.setContent(content);
        msg.setMsgType(msgType);
        msg.setStatus(ImStatus.MSG_STATUS_SENT);
        msg.setReplyToId(req.getReplyToId());
        msg.setCreatedBy(operator);
        msg.setUpdatedBy(operator);
        SqlWriters.insert(dsl, MESSAGE, msg);
        Long messageId = msg.getId();

        // 有界读取接收者：与会话列表成员上限保持一致，避免活跃大群每次发送都全量物化成员行
        List<ImConversationMemberDO> receivers = SqlWriters.fetchListBounded(dsl, MEMBER,
                ImConversationMemberDO.class,
                MEMBER.field("conversation_id", Long.class).eq(req.getConversationId())
                        .and(SqlWriters.notDeleted(MEMBER))
                        .and(MEMBER.field("status", String.class).eq(ImStatus.STATUS_ACTIVE))
                        .and(MEMBER.field("user_id", Long.class).ne(senderId)),
                UNREAD_MEMBER_LIMIT, MEMBER.field("id", Long.class).asc());
        List<Long> receiverIds = receivers.stream().map(ImConversationMemberDO::getUserId).toList();

        String preview = content.length() > PREVIEW_MAX ? content.substring(0, PREVIEW_MAX) + "…" : content;
        // 事件在事务提交后再发布：若在事务内同步推送，提交失败时接收方已收到消息但库里没有记录；
        // 反之接收方立刻拉取消息也可能读到未提交的旧数据。
        publishAfterCommit(new ImMessageSentEvent(conv.getTenantId(), "im", req.getConversationId(),
                messageId, senderId, receiverIds, conv.getConversationType(), preview));
        log.info("消息已发送 messageId={} conversationId={} senderId={} receiverCount={}",
                messageId, req.getConversationId(), senderId, receiverIds.size());
        return messageId;
    }

    /**
     * 在事务提交后发布事件；无事务上下文时立即发布（保持非 Spring/单元测试下的行为一致）。
     */
    private void publishAfterCommit(DomainEvent event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            eventPublisher.publish(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                eventPublisher.publish(event);
            }
        });
    }

    /** 会话消息分页（时间正序，聊天场景自顶向下）。须为成员。 */
    @Transactional(readOnly = true)
    public PageResult<MessageView> listMessages(Long conversationId, int page, int size) {
        requireMember(conversationId, currentUserId());
        Condition cond = MESSAGE.field("conversation_id", Long.class).eq(conversationId)
                .and(SqlWriters.notDeleted(MESSAGE));
        PageQuery q = PageQuery.of(page, size, null, null);
        var raw = SqlWriters.page(dsl, MESSAGE, ImMessageDO.class, cond, q,
                MESSAGE.field("created_at", LocalDateTime.class).asc(),
                MESSAGE.field("id", Long.class).asc());
        List<MessageView> views = raw.records().stream().map(this::toView).toList();
        return PageResult.of(raw.page(), raw.size(), raw.total(), views);
    }

    /** 消息详情（须为会话成员）。 */
    @Transactional(readOnly = true)
    public MessageView getById(Long id) {
        ImMessageDO msg = SqlWriters.fetchById(dsl, MESSAGE, ImMessageDO.class, id);
        if (msg == null) {
            throw BusinessException.of(CommonErrorCode.NOT_FOUND, "消息不存在: " + id);
        }
        requireMember(msg.getConversationId(), currentUserId());
        return toView(msg);
    }

    /** 撤回消息：仅本人、仅 SENT 态可撤回，撤回后正文清空。 */
    @Transactional
    public void recall(Long id) {
        Long userId = currentUserId();
        ImMessageDO msg = SqlWriters.fetchById(dsl, MESSAGE, ImMessageDO.class, id);
        if (msg == null) {
            throw BusinessException.of(CommonErrorCode.NOT_FOUND, "消息不存在: " + id);
        }
        if (msg.getSenderId() == null || !msg.getSenderId().equals(userId)) {
            throw BusinessException.of(CommonErrorCode.FORBIDDEN, "仅可撤回本人发送的消息");
        }
        // 仅 SENT 态可撤回：与 javadoc 口径一致，避免已撤回/系统态消息被重复覆盖
        if (!ImStatus.MSG_STATUS_SENT.equals(msg.getStatus())) {
            throw BusinessException.badRequest(
                    ImStatus.MSG_STATUS_RECALLED.equals(msg.getStatus()) ? "消息已撤回" : "当前消息状态不可撤回");
        }
        msg.setStatus(ImStatus.MSG_STATUS_RECALLED);
        msg.setContent(null);
        msg.setUpdatedBy(currentOperator());
        SqlWriters.updateByIdWithNulls(dsl, MESSAGE, id, msg, Set.of("content"));
    }

    /** 标记会话已读（当前用户）：把已读游标推进到会话内最大消息 id，且只前进不回退。 */
    @Transactional
    public void markRead(Long conversationId) {
        Long userId = currentUserId();
        requireMember(conversationId, userId);
        Long maxId = dsl.select(DSL.max(MESSAGE.field("id", Long.class)))
                .from(MESSAGE.table())
                .where(SqlWriters.withTenant(MESSAGE,
                        MESSAGE.field("conversation_id", Long.class).eq(conversationId)
                                .and(SqlWriters.notDeleted(MESSAGE))))
                .fetchOne(0, Long.class);
        if (maxId == null) {
            // 会话内已无消息（全部撤回/删除）：保留既有游标，不能把它清空成 null，
            // 否则历史已读状态会回退，旧消息重新变成未读。
            return;
        }
        // 条件更新保证游标只前进不回退：并发 markRead 时后到的旧值不会覆盖已推进的新值，
        // 也不会把刚被逻辑删除的成员行原样写回。
        Condition cursorAhead = MEMBER.field("last_read_message_id", Long.class).isNull()
                .or(MEMBER.field("last_read_message_id", Long.class).lessThan(maxId));
        dsl.update(MEMBER.table())
                .set(MEMBER.field("last_read_message_id", Long.class), maxId)
                .set(MEMBER.field("updated_at", LocalDateTime.class), LocalDateTime.now())
                .where(SqlWriters.withTenant(MEMBER, DSL.and(
                        MEMBER.field("user_id", Long.class).eq(userId),
                        MEMBER.field("conversation_id", Long.class).eq(conversationId),
                        SqlWriters.notDeleted(MEMBER),
                        cursorAhead)))
                .execute();
    }

    /**
     * 当前用户在所有会话中的未读消息总数。
     *
     * <p>成员行有界读取并按 {@link #UNREAD_CHUNK} 分片，每片以单条 COUNT 聚合求未读，
     * 各会话的已读游标经 OR 分支下推到 SQL，避免「全量成员 + 每会话一次 count」的线性放大。</p>
     */
    @Transactional(readOnly = true)
    public long unreadCount() {
        Long userId = currentUserId();
        Condition memberCond = SqlWriters.notDeleted(MEMBER)
                .and(MEMBER.field("user_id", Long.class).eq(userId))
                .and(MEMBER.field("status", String.class).eq(ImStatus.STATUS_ACTIVE));
        List<ImConversationMemberDO> myMembers = SqlWriters.fetchListBounded(dsl, MEMBER,
                ImConversationMemberDO.class, memberCond, UNREAD_MEMBER_LIMIT);
        long total = 0;
        for (int from = 0; from < myMembers.size(); from += UNREAD_CHUNK) {
            total += countUnreadChunk(myMembers.subList(from,
                    Math.min(from + UNREAD_CHUNK, myMembers.size())), userId);
        }
        return total;
    }

    private long countUnreadChunk(List<ImConversationMemberDO> members, Long userId) {
        List<Condition> branches = new ArrayList<>(members.size());
        List<Long> conversationIds = new ArrayList<>(members.size());
        for (ImConversationMemberDO m : members) {
            Condition branch = MESSAGE.field("conversation_id", Long.class).eq(m.getConversationId());
            if (m.getLastReadMessageId() != null) {
                branch = branch.and(MESSAGE.field("id", Long.class).gt(m.getLastReadMessageId()));
            }
            branches.add(branch);
            conversationIds.add(m.getConversationId());
        }
        Condition cond = SqlWriters.notDeleted(MESSAGE)
                .and(MESSAGE.field("sender_id", Long.class).ne(userId))
                // 与 computeUnread 同口径：已撤回消息不计入未读总数
                .and(MESSAGE.field("status", String.class).ne(ImStatus.MSG_STATUS_RECALLED))
                .and(MESSAGE.field("conversation_id", Long.class).in(conversationIds))
                .and(DSL.or(branches));
        return SqlWriters.count(dsl, MESSAGE, cond);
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

    private MessageView toView(ImMessageDO m) {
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

    private ImConversationDO requireConversation(Long conversationId) {
        ImConversationDO conv = SqlWriters.fetchById(dsl, CONVERSATION, ImConversationDO.class, conversationId);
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

    private ImConversationMemberDO fetchMember(Long conversationId, Long userId) {
        return SqlWriters.fetchOne(dsl, MEMBER, ImConversationMemberDO.class,
                MEMBER.field("conversation_id", Long.class).eq(conversationId)
                        .and(MEMBER.field("user_id", Long.class).eq(userId))
                        .and(SqlWriters.notDeleted(MEMBER)));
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
