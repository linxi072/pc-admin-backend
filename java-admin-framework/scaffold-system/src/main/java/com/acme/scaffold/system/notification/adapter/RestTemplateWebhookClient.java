package com.acme.scaffold.system.notification.adapter;

import com.acme.scaffold.common.net.OutboundTargetRules;
import com.acme.scaffold.system.notification.config.WebhookProperties;
import com.acme.scaffold.system.notification.domain.repository.WebhookClient;
import com.acme.scaffold.system.notification.domain.rule.WebhookSignatureRules;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/**
 * 基于 Spring {@link RestTemplate} 的 Webhook 实现（POST JSON）。
 * 连接 / 读超时由 {@code app.notifications.webhook.timeout-ms} 与
 * {@code connect-timeout-ms} 控制（默认 5000 / 2000ms）。
 *
 * <p><b>M18 签名</b>：当 {@code app.notifications.webhook.signing-key} 非空白时，
 * 对实际发出的原始 JSON 报文按 {@link WebhookSignatureRules} 生成 HMAC-SHA256 签名，
 * 注入 {@code X-Webhook-Signature}/{@code X-Webhook-Timestamp}/{@code X-Webhook-Nonce}
 * 三头（防篡改 + 时间戳/nonce 防重放）；留空则不做签名（向下兼容明文透传）。</p>
 *
 * <p><b>SSRF 防护（fail-closed）</b>：出站前经 {@link OutboundTargetRules} 校验目标地址
 * ——scheme 白名单 + 主机解析 + 内网/保留地址拦截（回环/链路本地/私网段/IPv6 ULA），
 * 解析失败同样拒绝；与告警出站共用同一口径。被拒目标抛 {@link IllegalStateException}
 * （与报文序列化失败同路径，通知按既有发送失败语义处理），不发 HTTP 请求。
 * 确有内网接收端的部署可经 {@code app.notifications.webhook.allow-private-network=true}
 * 显式放行。消息可自带 url（业务侧可控），因此该校验必须在每次出站前实时执行。</p>
 */
@Slf4j
@Component
public class RestTemplateWebhookClient implements WebhookClient {

    private final RestTemplate restTemplate;
    private final WebhookProperties properties;
    private final ObjectMapper objectMapper;

    public RestTemplateWebhookClient(RestTemplateBuilder builder, WebhookProperties properties,
                                     ObjectMapper objectMapper) {
        this(builder
                .setConnectTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()))
                .setReadTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                .build(), properties, objectMapper);
    }

    /** 包级测试构造：注入 RestTemplate 桩（字面 IP 目标不触网，离线可测）。 */
    RestTemplateWebhookClient(RestTemplate restTemplate, WebhookProperties properties,
                              ObjectMapper objectMapper) {
        this.restTemplate = restTemplate;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public void post(String url, Map<String, Object> body) {
        // SSRF 校验（fail-closed）：出站前拦截内网/保留目标与不可解析主机
        List<String> errors = OutboundTargetRules.validate(url, properties.isAllowPrivateNetwork());
        if (!errors.isEmpty()) {
            log.warn("通知 Webhook 目标被拒绝 url={} reason={}", url, String.join("; ", errors));
            throw new IllegalStateException("Webhook 目标被拒绝: " + String.join("; ", errors));
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Webhook 报文序列化失败", ex);
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String signingKey = properties.getSigningKey();
        if (signingKey != null && !signingKey.isBlank()) {
            long ts = System.currentTimeMillis();
            String nonce = WebhookSignatureRules.newNonce();
            String signature = WebhookSignatureRules.sign(signingKey, ts, nonce, json);
            headers.set(WebhookSignatureRules.SIGNATURE_HEADER, WebhookSignatureRules.buildHeader(signature));
            headers.set(WebhookSignatureRules.TIMESTAMP_HEADER, String.valueOf(ts));
            headers.set(WebhookSignatureRules.NONCE_HEADER, nonce);
        }
        restTemplate.postForEntity(url, new HttpEntity<>(json, headers), Void.class);
    }
}
