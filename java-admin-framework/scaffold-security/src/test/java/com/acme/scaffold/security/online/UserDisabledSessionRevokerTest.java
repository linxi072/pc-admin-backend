package com.acme.scaffold.security.online;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.acme.scaffold.common.event.domain.UserDisabledEvent;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** 用户禁用踢下线事件的有限重试与错误隔离回归（不依赖 Spring 容器）。 */
class UserDisabledSessionRevokerTest {

    @Test
    void retriesTransientFailureAndMarksOffline() {
        AtomicInteger calls = new AtomicInteger();
        OnlineSessionDataPort port = new StubPort(() -> {
            if (calls.incrementAndGet() < 3) {
                throw new IllegalStateException("transient db error");
            }
            return 2;
        });
        UserDisabledSessionRevoker revoker = new UserDisabledSessionRevoker(port);

        revoker.onEvent(event());

        assertEquals(3, calls.get());
        assertEquals(OnlineSessionDataPort.REASON_DISABLED, port.lastReason);
    }

    @Test
    void swallowsPersistentFailureAfterBoundedAttempts() {
        AtomicInteger calls = new AtomicInteger();
        OnlineSessionDataPort port = new StubPort(() -> {
            calls.incrementAndGet();
            throw new IllegalStateException("db down");
        });
        UserDisabledSessionRevoker revoker = new UserDisabledSessionRevoker(port);

        revoker.onEvent(event());

        assertEquals(3, calls.get());
    }

    private static UserDisabledEvent event() {
        return new UserDisabledEvent(null, "system", 42L, "alice", "ACTIVE", "admin", List.of());
    }

    private static final class StubPort implements OnlineSessionDataPort {

        private final java.util.function.Supplier<Integer> action;
        private String lastReason;

        private StubPort(java.util.function.Supplier<Integer> action) {
            this.action = action;
        }

        @Override
        public void registerSession(Long userId, String username, String displayName, String deviceId,
                                    String clientId, String ip, String userAgent) {
        }

        @Override
        public int markOfflineByUser(Long userId, String reason) {
            this.lastReason = reason;
            return action.get();
        }

        @Override
        public Boolean sessionState(Long userId, String deviceId) {
            return null;
        }

        @Override
        public void touch(Long userId, String deviceId) {
        }
    }
}
