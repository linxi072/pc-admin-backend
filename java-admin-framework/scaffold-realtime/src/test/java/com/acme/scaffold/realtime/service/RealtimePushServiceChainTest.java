package com.acme.scaffold.realtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.messaging.domain.Envelope;
import com.acme.scaffold.common.messaging.domain.MsgType;
import com.acme.scaffold.realtime.gateway.GatewayNode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;

/**
 * {@link RealtimePushService} 下行主链路回归（E17 目标线预研）。
 *
 * <p>覆盖契约：序列化失败/网关未启用一律返回 0（不虚增触达计数）；
 * 定向推送以 {@code String.valueOf(userId)} 为路由 key 构造 DATA 信封（seq 未分配）；
 * 返回值仅统计 {@link GatewayNode.DeliverStatus#DELIVERED}；
 * 广播以固定 key {@code broadcast} 逐连接统计。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RealtimePushServiceChainTest {

    @Mock
    private ObjectProvider<GatewayNode> gatewayNodeProvider;

    @Mock
    private GatewayNode gatewayNode;

    private ObjectMapper objectMapper;
    private RealtimePushService pushService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        pushService = new RealtimePushService(gatewayNodeProvider, objectMapper);
        when(gatewayNodeProvider.getIfAvailable()).thenReturn(gatewayNode);
    }

    private static GatewayNode.DeliverOutcome delivered(long seq, String connId) {
        return new GatewayNode.DeliverOutcome(GatewayNode.DeliverStatus.DELIVERED, seq, connId);
    }

    private static GatewayNode.DeliverOutcome of(GatewayNode.DeliverStatus status) {
        return new GatewayNode.DeliverOutcome(status, -1L, null);
    }

    // ================================================================ 网关未启用降级

    @Test
    void sendToUser_gatewayAbsent_degradesToZero() {
        when(gatewayNodeProvider.getIfAvailable()).thenReturn(null);

        int hit = pushService.sendToUser(42L, RealtimePushService.TYPE_NOTIFICATION, "hello");

        assertThat(hit).isZero();
        verify(gatewayNode, never()).deliver(anyString(), any(Envelope.class), anyBoolean(), anyLong());
    }

    @Test
    void broadcast_gatewayAbsent_degradesToZero() {
        when(gatewayNodeProvider.getIfAvailable()).thenReturn(null);

        int hit = pushService.broadcast(RealtimePushService.TYPE_NOTIFICATION, "hello");

        assertThat(hit).isZero();
        verify(gatewayNode, never()).broadcast(any(Envelope.class), anyBoolean(), anyLong());
    }

    // ================================================================ 序列化失败放弃

    @Test
    void sendToUser_serializationFailure_givesUpWithoutGatewayLookup() throws Exception {
        ObjectMapper brokenMapper = org.mockito.Mockito.mock(ObjectMapper.class);
        RealtimePushService brokenService = new RealtimePushService(gatewayNodeProvider, brokenMapper);
        when(brokenMapper.writeValueAsBytes(any()))
                .thenThrow(new JsonProcessingException("boom") {
                });

        int hit = brokenService.sendToUser(42L, RealtimePushService.TYPE_UNREAD_MESSAGE, "payload");

        assertThat(hit).isZero();
        // 序列化先行：失败即放弃，不得触达网关查找与投递
        verify(gatewayNodeProvider, never()).getIfAvailable();
        verify(gatewayNode, never()).deliver(anyString(), any(Envelope.class), anyBoolean(), anyLong());
    }

    @Test
    void sendToUsers_serializationFailure_givesUpWithoutDeliver() throws Exception {
        ObjectMapper brokenMapper = org.mockito.Mockito.mock(ObjectMapper.class);
        RealtimePushService brokenService = new RealtimePushService(gatewayNodeProvider, brokenMapper);
        when(brokenMapper.writeValueAsBytes(any()))
                .thenThrow(new JsonProcessingException("boom") {
                });

        Collection<Long> userIds = List.of(1L, 2L, 3L);
        int hit = brokenService.sendToUsers(userIds, RealtimePushService.TYPE_TODO_REMINDER, "task");

        assertThat(hit).isZero();
        verify(gatewayNode, never()).deliver(anyString(), any(Envelope.class), anyBoolean(), anyLong());
    }

    // ================================================================ 定向推送

    @Test
    void sendToUser_delivered_countsOneAndRoutesByUserKey() {
        ArgumentCaptor<Envelope> envelopeCaptor = ArgumentCaptor.forClass(Envelope.class);
        when(gatewayNode.deliver(eq("42"), envelopeCaptor.capture(), eq(true), anyLong()))
                .thenReturn(delivered(1L, "conn-1"));

        int hit = pushService.sendToUser(42L, RealtimePushService.TYPE_UNREAD_MESSAGE, "msg-9");

        assertThat(hit).isEqualTo(1);
        Envelope envelope = envelopeCaptor.getValue();
        assertThat(envelope.seq()).isEqualTo(Envelope.SEQ_UNASSIGNED);
        assertThat(envelope.type()).isEqualTo(MsgType.DATA);
        assertThat(envelope.key()).isEqualTo("42");
        assertThat(envelope.traceId()).isEmpty();
        String payload = new String(envelope.payload(), StandardCharsets.UTF_8);
        assertThat(payload).contains("\"type\":\"UNREAD_MESSAGE\"").contains("msg-9");
    }

    @Test
    void sendToUser_notDelivered_countsZero() {
        when(gatewayNode.deliver(eq("7"), any(Envelope.class), eq(true), anyLong()))
                .thenReturn(of(GatewayNode.DeliverStatus.NOT_LOCAL))
                .thenReturn(of(GatewayNode.DeliverStatus.SESSION_CLOSED));

        assertThat(pushService.sendToUser(7L, RealtimePushService.TYPE_NOTIFICATION, "n1")).isZero();
        assertThat(pushService.sendToUser(7L, RealtimePushService.TYPE_NOTIFICATION, "n2")).isZero();
    }

    // ================================================================ 批量推送

    @Test
    void sendToUsers_mixedOutcomes_countsOnlyDelivered() {
        java.util.List<Long> userIds = java.util.Arrays.asList(1L, 2L, 3L, 4L);
        when(gatewayNode.deliver(anyString(), any(Envelope.class), eq(true), anyLong()))
                .thenReturn(delivered(1L, "c1"))
                .thenReturn(of(GatewayNode.DeliverStatus.NOT_LOCAL))
                .thenReturn(delivered(2L, "c3"))
                .thenReturn(of(GatewayNode.DeliverStatus.DROPPED_OLDEST));

        int hit = pushService.sendToUsers(userIds, RealtimePushService.TYPE_TODO_REMINDER, "task-1");

        assertThat(hit).isEqualTo(2);
        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(gatewayNode, org.mockito.Mockito.times(4))
                .deliver(keys.capture(), any(Envelope.class), eq(true), anyLong());
        assertThat(keys.getAllValues()).containsExactly("1", "2", "3", "4");
    }

    @Test
    void sendToUsers_emptyCollection_countsZero() {
        int hit = pushService.sendToUsers(List.of(), RealtimePushService.TYPE_NOTIFICATION, "n");

        assertThat(hit).isZero();
        verify(gatewayNode, never()).deliver(anyString(), any(Envelope.class), anyBoolean(), anyLong());
    }

    // ================================================================ 广播

    @Test
    void broadcast_countsDeliveredConnectionsAndUsesBroadcastKey() {
        ArgumentCaptor<Envelope> envelopeCaptor = ArgumentCaptor.forClass(Envelope.class);
        when(gatewayNode.broadcast(envelopeCaptor.capture(), eq(true), anyLong()))
                .thenReturn(List.of(
                        delivered(1L, "c1"),
                        of(GatewayNode.DeliverStatus.DROPPED_OLDEST),
                        delivered(2L, "c3"),
                        of(GatewayNode.DeliverStatus.SESSION_CLOSED)));

        int hit = pushService.broadcast(RealtimePushService.TYPE_NOTIFICATION, "notice");

        assertThat(hit).isEqualTo(2);
        Envelope envelope = envelopeCaptor.getValue();
        assertThat(envelope.key()).isEqualTo("broadcast");
        assertThat(envelope.type()).isEqualTo(MsgType.DATA);
        assertThat(envelope.seq()).isEqualTo(Envelope.SEQ_UNASSIGNED);
        String payload = new String(envelope.payload(), StandardCharsets.UTF_8);
        assertThat(payload).contains("\"type\":\"NOTIFICATION\"").contains("notice");
        // 广播仅调用一次：扇出由 GatewayNode 逐连接下发，服务层不重复构造信封
        verify(gatewayNode, org.mockito.Mockito.times(1))
                .broadcast(any(Envelope.class), eq(true), anyLong());
        verify(gatewayNode, never()).deliver(anyString(), any(Envelope.class), anyBoolean(), anyLong());
    }
}
