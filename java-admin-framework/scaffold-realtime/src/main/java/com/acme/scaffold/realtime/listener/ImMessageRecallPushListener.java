package com.acme.scaffold.realtime.listener;

import com.acme.scaffold.common.event.DomainEventListener;
import com.acme.scaffold.common.event.domain.ImMessageRecalledEvent;
import com.acme.scaffold.realtime.service.RealtimePushService;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;

import org.springframework.stereotype.Component;

/**
 * 站内消息撤回实时推送订阅者（R48 · 撤回实时回收）。
 *
 * <p>订阅 {@link ImMessageRecalledEvent}：消息撤回落库后由 im 模块发布，本订阅者经
 * {@link RealtimePushService} 把 IM_RECALL 摘要实时推送给会话全体在线成员（含发送者本人，
 * 多端登录场景下其他端也需即时置灰；重复置灰幂等无害）。前端据此把对应消息即时置灰，
 * 不再依赖下一次 REST 拉取。推送失败被 {@code DefaultEventPublisher} 错误隔离，
 * 不影响撤回落库。</p>
 */
@Slf4j
@Component
public class ImMessageRecallPushListener implements DomainEventListener<ImMessageRecalledEvent> {

    /** 实时消息类型标识（前端据此把对应消息置灰）。 */
    public static final String TYPE_IM_RECALL = "IM_RECALL";

    private final ObjectProvider<RealtimePushService> pushServiceProvider;

    public ImMessageRecallPushListener(ObjectProvider<RealtimePushService> pushServiceProvider) {
        this.pushServiceProvider = pushServiceProvider;
    }

    @Override
    public Class<ImMessageRecalledEvent> eventType() {
        return ImMessageRecalledEvent.class;
    }

    @Override
    public void onEvent(ImMessageRecalledEvent event) {
        RealtimePushService pushService = pushServiceProvider.getIfAvailable();
        if (pushService == null) {
            return;
        }
        int delivered = pushService.sendToUsers(event.getMemberIds(), TYPE_IM_RECALL, Map.of(
                "conversationId", event.getConversationId(),
                "messageId", event.getMessageId(),
                "senderId", event.getSenderId()));
        if (delivered == 0) {
            log.debug("IM 撤回通知无在线接收方 conversationId={} messageId={}",
                    event.getConversationId(), event.getMessageId());
        }
    }
}
