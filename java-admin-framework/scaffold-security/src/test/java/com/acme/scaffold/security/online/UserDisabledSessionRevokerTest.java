package com.acme.scaffold.security.online;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.acme.scaffold.common.event.domain.UserDisabledEvent;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

/**
 * 用户禁用事件 → 踢下线订阅者（UserDisabledSessionRevoker）回归测试：
 * 以 DISABLED 原因标记全量会话离线、异常自愈不拖累事件总线。
 */
class UserDisabledSessionRevokerTest {

    private OnlineSessionDataPort port;
    private UserDisabledSessionRevoker revoker;

    @BeforeEach
    void setUp() {
        port = mock(OnlineSessionDataPort.class);
        revoker = new UserDisabledSessionRevoker(port);
    }

    @Test
    void eventTypeShouldBindToUserDisabledEvent() {
        assertEquals(UserDisabledEvent.class, revoker.eventType());
    }

    @Test
    void shouldMarkAllSessionsOfflineWithDisabledReason() {
        UserDisabledEvent event = new UserDisabledEvent(7L, "system:user", 42L, "alice",
                "ACTIVE", "admin", List.of("USER"));
        org.mockito.Mockito.when(port.markOfflineByUser(42L,
                OnlineSessionDataPort.REASON_DISABLED)).thenReturn(2);

        revoker.onEvent(event);

        verify(port).markOfflineByUser(42L, OnlineSessionDataPort.REASON_DISABLED);
    }

    @Test
    void portFailureShouldBeSwallowedToProtectEventBus() {
        UserDisabledEvent event = new UserDisabledEvent(7L, "system:user", 42L, "alice",
                "ACTIVE", "admin", List.of("USER"));
        org.mockito.Mockito.when(port.markOfflineByUser(ArgumentMatchers.anyLong(),
                ArgumentMatchers.anyString())).thenThrow(new IllegalStateException("db down"));

        assertDoesNotThrow(() -> revoker.onEvent(event));
    }
}
