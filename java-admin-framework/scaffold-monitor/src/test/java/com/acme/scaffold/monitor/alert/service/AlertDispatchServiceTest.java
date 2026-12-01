package com.acme.scaffold.monitor.alert.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.acme.scaffold.monitor.alert.AlertInboxEntry;
import com.acme.scaffold.monitor.entity.AlertRule;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

/**
 * 告警出站分发 SSRF 防护回归：内网/不可解析目标在出站前被拦截，不发任何 HTTP 请求；
 * 放行开关开启时内网目标可出站（逃生口语义）。
 */
class AlertDispatchServiceTest {

    private RestTemplate restTemplate;
    private AlertRule webhookRule;
    private AlertInboxEntry entry;

    @BeforeEach
    void setUp() {
        restTemplate = mock(RestTemplate.class);
        webhookRule = new AlertRule();
        webhookRule.setId(1L);
        webhookRule.setRuleName("内网探测");
        webhookRule.setChannelType("WEBHOOK");
        entry = new AlertInboxEntry(
                "evt-1", Instant.parse("2026-01-01T00:00:00Z"), "firing",
                "[规则] 内网探测", "WARNING", "summary", "rules-engine", null, null);
    }

    @Test
    void loopbackTargetShouldBeBlockedBeforeHttpCall() {
        webhookRule.setChannelConfig("http://127.0.0.1:9090/hook");
        AlertDispatchService service = new AlertDispatchService(restTemplate, false);

        service.dispatch(webhookRule, entry, BigDecimal.valueOf(90));

        verify(restTemplate, never()).postForEntity(anyString(), any(), any(Class.class));
    }

    @Test
    void privateRangeTargetShouldBeBlockedBeforeHttpCall() {
        webhookRule.setChannelConfig("http://169.254.169.254/latest/meta-data");
        AlertDispatchService service = new AlertDispatchService(restTemplate, false);

        service.dispatch(webhookRule, entry, BigDecimal.valueOf(90));

        verify(restTemplate, never()).postForEntity(anyString(), any(), any(Class.class));
    }

    @Test
    void unresolvableHostShouldBeBlockedFailClosed() {
        webhookRule.setChannelConfig("https://no-such-host.invalid/hook");
        // 离线桩：解析一律失败（UnknownHostException 路径经 resolve 包装后同样 fail-closed）
        AlertDispatchService service = new AlertDispatchService(restTemplate, false, host -> {
            throw new java.net.UnknownHostException(host);
        });

        service.dispatch(webhookRule, entry, BigDecimal.valueOf(90));

        verify(restTemplate, never()).postForEntity(anyString(), any(), any(Class.class));
    }

    @Test
    void emptyResolutionShouldBeBlockedFailClosed() {
        webhookRule.setChannelConfig("https://empty-resolver.invalid/hook");
        AlertDispatchService service = new AlertDispatchService(restTemplate, false,
                host -> new java.net.InetAddress[0]);

        service.dispatch(webhookRule, entry, BigDecimal.valueOf(90));

        verify(restTemplate, never()).postForEntity(anyString(), any(), any(Class.class));
    }

    @Test
    void allowPrivateNetworkShouldLetInternalTargetThrough() {
        webhookRule.setChannelConfig("http://127.0.0.1:9090/hook");
        AlertDispatchService service = new AlertDispatchService(restTemplate, true);

        service.dispatch(webhookRule, entry, BigDecimal.valueOf(90));

        verify(restTemplate).postForEntity(anyString(), any(), any(Class.class));
    }

    @Test
    void inboxChannelAndBlankConfigShouldSkipDispatchWithoutValidation() {
        AlertRule inboxRule = new AlertRule();
        inboxRule.setId(2L);
        inboxRule.setRuleName("仅入箱");
        inboxRule.setChannelType("INBOX");
        inboxRule.setChannelConfig("http://127.0.0.1/hook");
        AlertDispatchService service = new AlertDispatchService(restTemplate, false);

        service.dispatch(inboxRule, entry, BigDecimal.valueOf(90));

        webhookRule.setChannelConfig("   ");
        service.dispatch(webhookRule, entry, BigDecimal.valueOf(90));

        verify(restTemplate, never()).postForEntity(anyString(), any(), any(Class.class));
    }
}
