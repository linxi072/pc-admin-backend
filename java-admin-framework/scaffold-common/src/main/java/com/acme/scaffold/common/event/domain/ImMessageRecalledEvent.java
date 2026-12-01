package com.acme.scaffold.common.event.domain;

import com.acme.scaffold.common.event.DomainEvent;

import java.util.List;

/**
 * 站内消息已撤回事件（R48 · 撤回实时回收）。
 *
 * <p>由 {@code scaffold-im} 模块在「消息撤回落库」后发布，订阅方（realtime 经 WebSocket
 * 向会话在线成员实时推送 IM_RECALL）据此把本地消息即时置灰——撤回不再依赖接收端
 * 下次 REST 拉取才可见。事件与 {@link ImMessageSentEvent} 同构：仅携带轻量摘要，
 * 不广播完整消息体。</p>
 *
 * <p>接收方为会话全体 ACTIVE 成员（含发送者本人——多端登录场景下，其他端也需即时置灰；
 * 发送端本地已由操作反馈处理，重复置灰幂等无害）。</p>
 */
public class ImMessageRecalledEvent extends DomainEvent {

    /** 会话主键。 */
    private final Long conversationId;

    /** 被撤回的消息主键。 */
    private final Long messageId;

    /** 执行撤回的用户（即消息发送者本人）。 */
    private final Long senderId;

    /** 通知对象：会话全体 ACTIVE 成员（含发送者本人，多端场景幂等置灰）。 */
    private final List<Long> memberIds;

    public ImMessageRecalledEvent(Long tenantId, String source, Long conversationId,
                                  Long messageId, Long senderId, List<Long> memberIds) {
        super(tenantId, source);
        this.conversationId = conversationId;
        this.messageId = messageId;
        this.senderId = senderId;
        this.memberIds = memberIds;
    }

    public Long getConversationId() {
        return conversationId;
    }

    public Long getMessageId() {
        return messageId;
    }

    public Long getSenderId() {
        return senderId;
    }

    public List<Long> getMemberIds() {
        return memberIds;
    }
}
