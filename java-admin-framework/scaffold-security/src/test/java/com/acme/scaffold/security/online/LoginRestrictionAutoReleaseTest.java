package com.acme.scaffold.security.online;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.DefaultApplicationArguments;

/**
 * 登录限制到期自动解除回归测试：定时任务（LoginRestrictionJob）与启动补偿
 * （LoginRestrictionRunner）都调用 releaseExpired，且异常自愈不影响调度/启动。
 */
class LoginRestrictionAutoReleaseTest {

    private LoginRestrictionDataPort port;

    @BeforeEach
    void setUp() {
        port = mock(LoginRestrictionDataPort.class);
    }

    @Test
    void scheduledJobShouldReleaseExpiredRestrictions() {
        Mockito.when(port.releaseExpired()).thenReturn(3);
        new LoginRestrictionJob(port).run();

        verify(port).releaseExpired();
    }

    @Test
    void scheduledJobFailureShouldBeSwallowedForNextCycle() {
        Mockito.when(port.releaseExpired()).thenThrow(new IllegalStateException("db down"));

        assertDoesNotThrow(() -> new LoginRestrictionJob(port).run());
    }

    @Test
    void startupRunnerShouldReleaseExpiredRestrictions() {
        Mockito.when(port.releaseExpired()).thenReturn(1);
        new LoginRestrictionRunner(port).run(new DefaultApplicationArguments());

        verify(port).releaseExpired();
    }

    @Test
    void startupRunnerFailureShouldNotAffectBoot() {
        Mockito.when(port.releaseExpired()).thenThrow(new IllegalStateException("db down"));

        assertDoesNotThrow(() ->
                new LoginRestrictionRunner(port).run(new DefaultApplicationArguments()));
    }

    @Test
    void runnerShouldNotTouchOtherPorts() {
        Mockito.when(port.releaseExpired()).thenReturn(0);
        LoginRestrictionDataPort other = mock(LoginRestrictionDataPort.class);
        new LoginRestrictionRunner(port).run(new DefaultApplicationArguments());

        verify(other, never()).releaseExpired();
        verify(port).releaseExpired();
        verify(other, never()).findActive(any());
    }
}
