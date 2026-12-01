package com.acme.scaffold.system.notification.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.notification.Channel;
import com.acme.scaffold.common.notification.NotificationMessage;
import com.acme.scaffold.common.notification.NotificationPort;
import com.acme.scaffold.common.tenant.TenantContext;
import com.acme.scaffold.system.notification.config.NotificationFailoverProperties;
import com.acme.scaffold.system.notification.config.NotificationRetryProperties;
import com.acme.scaffold.system.notifydigest.service.NotificationDigestService;
import com.acme.scaffold.system.notifylog.service.NotificationRecordRecorder;
import com.acme.scaffold.system.notifymgmt.service.NotificationTemplateService;
import com.acme.scaffold.system.notifypref.service.NotificationPreferenceService;
import com.acme.scaffold.system.notifyquiet.service.NotificationQuietHoursService;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.TaskScheduler;

/**
 * 通知异步派发租户上下文传播回归：dispatchAsync 在 notificationExecutor 线程池执行，
 * 历史实现不传递租户上下文——强隔离开启时异步线程无作用域，偏好/免打扰/总开关/地址反查
 * 等自动装饰读按默认租户过滤无行，过滤链路整体降级为默认放行。现提交前快照
 * {@link TenantContext#current()}，异步线程内经 {@link TenantContext#callWith} 恢复，
 * 任务结束后恢复线程原作用域（不污染池线程）；调用线程无作用域（系统级触发）保持既有行为。
 */
class NotificationDispatchContextPropagationTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void asyncDispatchShouldInheritCallerTenantScope() throws Exception {
        AtomicReference<TenantContext.TenantScope> seen = new AtomicReference<>();
        NotificationService service = service(capturePort(seen),
                command -> new Thread(command).start());
        TenantContext.set(7L, false);

        int delivered = service.dispatchAsync(message()).get(5, TimeUnit.SECONDS);

        assertEquals(1, delivered);
        assertNotNull(seen.get(), "投递应实际发生并捕获到作用域");
        assertEquals(7L, seen.get().tenantId(), "异步投递应继承调用线程的租户作用域");
        assertFalse(seen.get().platformAdmin(), "平台管理员标记应随快照一致传播");
    }

    @Test
    void asyncDispatchShouldInheritBypassScope() throws Exception {
        AtomicReference<TenantContext.TenantScope> seen = new AtomicReference<>();
        NotificationService service = service(capturePort(seen),
                command -> new Thread(command).start());
        TenantContext.set(7L, false);

        // 在旁路作用域内提交异步派发（平台管理路径的典型形态）
        Integer delivered = TenantContext.runWithBypass(() ->
                service.dispatchAsync(message()).join());

        assertEquals(1, delivered);
        assertEquals(7L, seen.get().tenantId(), "应以提交时刻的调用线程作用域为准");
        assertTrue(seen.get().bypass(), "旁路标记应随快照传播（平台管理路径语义）");
        assertFalse(TenantContext.isBypass(), "调用线程的旁路作用域不受异步任务影响");
    }

    @Test
    void asyncDispatchWithoutCallerContextShouldStayUnscoped() throws Exception {
        AtomicReference<TenantContext.TenantScope> seen = new AtomicReference<>();
        NotificationService service = service(capturePort(seen),
                command -> new Thread(command).start());
        TenantContext.clear();

        int delivered = service.dispatchAsync(message()).get(5, TimeUnit.SECONDS);

        assertEquals(1, delivered);
        assertNull(seen.get(), "调用线程无作用域时异步派发保持既有行为（不伪造作用域）");
    }

    @Test
    void poolThreadContextShouldBeRestoredAfterDispatch() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            NotificationService service = service(capturePort(new AtomicReference<>()), pool);
            TenantContext.set(7L, false);

            service.dispatchAsync(message()).get(5, TimeUnit.SECONDS);

            AtomicReference<TenantContext.TenantScope> after = new AtomicReference<>();
            CompletableFuture.runAsync(() -> after.set(TenantContext.current()), pool)
                    .get(5, TimeUnit.SECONDS);
            assertNull(after.get(), "callWith 结束后应恢复池线程原作用域（无残留）");
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------
    // 装配辅助：手动构造 + mock 协作服务（先例 ExportContextPropagationTest）
    // ------------------------------------------------------------------

    private static NotificationMessage message() {
        return new NotificationMessage(Channel.IN_APP, "标题", "内容");
    }

    private static NotificationPort capturePort(AtomicReference<TenantContext.TenantScope> seen) {
        return new NotificationPort() {
            @Override
            public boolean supports(Channel channel) {
                return channel == Channel.IN_APP;
            }

            @Override
            public int dispatch(NotificationMessage message) {
                seen.set(TenantContext.current());
                return 1;
            }
        };
    }

    private static NotificationService service(NotificationPort port, Executor executor) {
        NotificationQuietHoursService quiet = mock(NotificationQuietHoursService.class);
        when(quiet.applyQuietHours(any())).thenAnswer(inv -> inv.getArgument(0));
        NotificationPreferenceService pref = mock(NotificationPreferenceService.class);
        when(pref.applyPreferences(any())).thenAnswer(inv -> inv.getArgument(0));
        NotificationDigestService digest = mock(NotificationDigestService.class);
        when(digest.enqueue(any())).thenReturn(NotificationDigestService.NOT_DIGESTED);
        NotificationRetryProperties retry = mock(NotificationRetryProperties.class);
        when(retry.isEnabled()).thenReturn(false);
        when(retry.getTimeoutMs()).thenReturn(0L);
        NotificationFailoverProperties failover = mock(NotificationFailoverProperties.class);
        when(failover.isEnabled()).thenReturn(false);

        return new NotificationService(List.of(port),
                mock(NotificationTemplateService.class),
                mock(NotificationRecordRecorder.class),
                pref, quiet, retry, failover, digest,
                mock(TaskScheduler.class), executor);
    }
}
