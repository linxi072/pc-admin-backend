package com.acme.scaffold.system.notification.adapter;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.acme.scaffold.system.notification.config.WebhookProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

/**
 * 通知 Webhook 出站 SSRF 防护回归：内网/不可解析目标在出站前被拦截（抛
 * IllegalStateException，不发任何 HTTP 请求）；放行开关开启时内网目标可出站（逃生口语义）。
 */
class RestTemplateWebhookClientTest {

    private RestTemplate restTemplate;
    private WebhookProperties properties;

    @BeforeEach
    void setUp() {
        restTemplate = mock(RestTemplate.class);
        properties = new WebhookProperties();
    }

    @Test
    void loopbackTargetShouldBeBlockedBeforeHttpCall() {
        properties.setEnabled(true);
        RestTemplateWebhookClient client = new RestTemplateWebhookClient(
                restTemplate, properties, new ObjectMapper());

        assertThrows(IllegalStateException.class,
                () -> client.post("http://127.0.0.1:9090/hook", Map.of("title", "t")));

        verify(restTemplate, never()).postForEntity(anyString(), any(), any(Class.class));
    }

    @Test
    void metadataTargetShouldBeBlockedBeforeHttpCall() {
        properties.setEnabled(true);
        RestTemplateWebhookClient client = new RestTemplateWebhookClient(
                restTemplate, properties, new ObjectMapper());

        assertThrows(IllegalStateException.class,
                () -> client.post("http://169.254.169.254/latest/meta-data", Map.of("title", "t")));

        verify(restTemplate, never()).postForEntity(anyString(), any(), any(Class.class));
    }

    @Test
    void unresolvableHostShouldBeBlockedFailClosed() {
        properties.setEnabled(true);
        RestTemplateWebhookClient client = new RestTemplateWebhookClient(
                restTemplate, properties, new ObjectMapper());

        // .invalid 保留 TLD 必然无法解析（离线环境同样 fail-closed）
        assertThrows(IllegalStateException.class,
                () -> client.post("https://no-such-host.invalid/hook", Map.of("title", "t")));

        verify(restTemplate, never()).postForEntity(anyString(), any(), any(Class.class));
    }

    @Test
    void allowPrivateNetworkShouldLetInternalTargetThrough() {
        properties.setEnabled(true);
        properties.setAllowPrivateNetwork(true);
        RestTemplateWebhookClient client = new RestTemplateWebhookClient(
                restTemplate, properties, new ObjectMapper());

        client.post("http://127.0.0.1:9090/hook", Map.of("title", "t"));

        verify(restTemplate).postForEntity(anyString(), any(), any(Class.class));
    }

    @Test
    void publicLiteralIpShouldPassThrough() {
        properties.setEnabled(true);
        RestTemplateWebhookClient client = new RestTemplateWebhookClient(
                restTemplate, properties, new ObjectMapper());

        // 203.0.113.0/24 文档保留段（非内网段），字面 IP 不触网
        client.post("http://203.0.113.10/hook", Map.of("title", "t"));

        verify(restTemplate).postForEntity(anyString(), any(), any(Class.class));
    }

    @Test
    void rejectionMessageShouldCarryReason() {
        properties.setEnabled(true);
        RestTemplateWebhookClient client = new RestTemplateWebhookClient(
                restTemplate, properties, new ObjectMapper());

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> client.post("http://10.0.0.5/hook", Map.of("title", "t")));
        assertTrue(ex.getMessage().contains("拒绝"));
    }
}
