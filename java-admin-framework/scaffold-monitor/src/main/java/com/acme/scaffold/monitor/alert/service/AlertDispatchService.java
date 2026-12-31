package com.acme.scaffold.monitor.alert.service;

import com.acme.scaffold.common.net.OutboundUrlRules;
import com.acme.scaffold.monitor.alert.AlertInboxEntry;
import com.acme.scaffold.monitor.alert.rules.AlertRuleRules;
import com.acme.scaffold.monitor.entity.AlertRuleDO;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.HttpURLConnection;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;

import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/**
 * 告警出站分发服务：将触发的规则告警可选地推送至配置的 Webhook 地址。
 *
 * <p>仅当规则渠道类型为 {@code WEBHOOK} 且 {@code channelConfig} 非空时出站；
 * 其余渠道（{@code INBOX}）仅入收件箱，不发网络请求。出站使用带超时（连接 3s / 读取 5s）
 * 的 {@link RestTemplate}；非法/内网地址直接拒绝且不重试，网络或 HTTP 失败向上抛出，
 * 由 {@code AlertRuleService.evaluateRule} 回退 firing 边沿以便下周期重试——告警入收件箱的事实不受影响。</p>
 */
@Slf4j
@Service
public class AlertDispatchService {

    private final RestTemplate restTemplate;

    public AlertDispatchService() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod) throws IOException {
                super.prepareConnection(connection, httpMethod);
                // 禁止自动跟随重定向，避免公网地址 302 跳转至内网目标（SSRF）
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.restTemplate = new RestTemplate(factory);
    }

    /**
     * 分发触发的告警到出站渠道。
     *
     * @param rule   命中的规则（含渠道类型与配置）
     * @param entry  合成告警条目（入收件箱的同一条）
     * @param actual 命中时的实际指标值（随报文外发便于接收端定位）
     */
    public void dispatch(AlertRuleDO rule, AlertInboxEntry entry, BigDecimal actual) {
        if (AlertRuleRules.ChannelType.WEBHOOK != AlertRuleRules.parseChannelType(rule.getChannelType())) {
            return;
        }
        String url = rule.getChannelConfig();
        if (!AlertRuleRules.isValidWebhookUrl(url)) {
            log.warn("告警规则[{}]出站 Webhook 地址非法或指向内网，已拒绝分发", rule.getRuleName());
            return;
        }
        try {
            if (!OutboundUrlRules.isPublicHost(URI.create(url.trim()).getHost())) {
                log.warn("告警规则[{}]出站 Webhook 目标解析为非公网地址，已拒绝分发", rule.getRuleName());
                return;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ruleName", rule.getRuleName());
            body.put("metricKey", rule.getMetricKey());
            body.put("actual", actual == null ? null : actual.toPlainString());
            body.put("threshold", rule.getThreshold() == null ? null : rule.getThreshold().toPlainString());
            body.put("severity", entry.getSeverity());
            body.put("summary", entry.getSummary());
            body.put("firedAt", entry.getReceivedAt() == null ? null : entry.getReceivedAt().toEpochMilli());
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            restTemplate.postForEntity(url, new HttpEntity<>(body, headers), String.class);
            log.info("告警规则[{}]出站 Webhook 分发成功: {}", rule.getRuleName(), url);
        } catch (RestClientException e) {
            // 可重试的传输/HTTP 失败必须上抛，否则 AlertRuleService 的 firing 边沿回退永远不会触发
            log.warn("告警规则[{}]出站 Webhook 分发失败: {}", rule.getRuleName(), url, e);
            throw new IllegalStateException("告警 Webhook 分发失败: " + rule.getRuleName(), e);
        }
    }

}
