package com.acme.scaffold.realtime.listener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.event.domain.ImMessageRecalledEvent;
import com.acme.scaffold.realtime.service.RealtimePushService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

/**
 * IM 撤回实时推送订阅者回归：撤回事件经 IM_RECALL 推给全体成员；网关缺失（或
 * RealtimePushService 不可用）时静默跳过，不影响撤回落库。
 */
class ImMessageRecallPushListenerTest {

    private ObjectProvider<RealtimePushService> provider;
    private RealtimePushService pushService;
    private ImMessageRecallPushListener listener;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        provider = mock(ObjectProvider.class);
        pushService = mock(RealtimePushService.class);
        listener = new ImMessageRecallPushListener(provider);
    }

    @Test
    void recallEventShouldBePushedToAllMembers() {
        when(provider.getIfAvailable()).thenReturn(pushService);
        when(pushService.sendToUsers(anyCollection(), any(), any())).thenReturn(2);

        listener.onEvent(new ImMessageRecalledEvent(1L, "im", 5L, 9L, 7L, List.of(7L, 2L)));

        ArgumentCaptor<String> typeCaptor = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payloadCaptor =
                ArgumentCaptor.forClass(Map.class);
        verify(pushService).sendToUsers(eq(List.of(7L, 2L)), typeCaptor.capture(), payloadCaptor.capture());
        assertEquals(ImMessageRecallPushListener.TYPE_IM_RECALL, typeCaptor.getValue());
        assertEquals(5L, payloadCaptor.getValue().get("conversationId"));
        assertEquals(9L, payloadCaptor.getValue().get("messageId"));
        assertEquals(7L, payloadCaptor.getValue().get("senderId"));
    }

    @Test
    void missingPushServiceShouldSkipSilently() {
        when(provider.getIfAvailable()).thenReturn(null);

        listener.onEvent(new ImMessageRecalledEvent(1L, "im", 5L, 9L, 7L, List.of(7L)));

        org.mockito.Mockito.verifyNoInteractions(pushService);
    }

    @Test
    void zeroDeliveryShouldNotThrow() {
        when(provider.getIfAvailable()).thenReturn(pushService);
        when(pushService.sendToUsers(anyCollection(), any(), any())).thenReturn(0);

        // 全员离线：delivered=0 不抛异常（debug 日志分支）
        listener.onEvent(new ImMessageRecalledEvent(1L, "im", 5L, 9L, 7L, List.of(7L)));
        verify(pushService).sendToUsers(anyCollection(), eq(ImMessageRecallPushListener.TYPE_IM_RECALL), any());
    }
}
