package com.acme.scaffold.monitor.alert.service;

import com.acme.scaffold.monitor.alert.AlertInboxEntry;
import com.acme.scaffold.monitor.alert.AlertProperties;
import com.acme.scaffold.monitor.alert.rules.AlertRuleRules;
import com.acme.scaffold.monitor.alert.rules.AlertWebhookTargetRules;
import com.acme.scaffold.monitor.entity.AlertRule;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;

import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

/**
 * 告警出站分发服务：将触发的规则告警可选地推送至配置的 Webhook 地址。
 *
 * <p>仅当规则渠道类型为 {@code WEBHOOK} 且 {@code channelConfig} 非空时出站；
 * 其余渠道（{@code INBOX}）仅入收件箱，不发网络请求。出站使用带超时（连接 3s / 读取 5s）
 * 的 {@link RestTemplate}，失败仅记日志不阻断评估链路——告警入收件箱的事实不受影响。</p>
 *
 * <p><b>SSRF 防护（fail-closed）</b>：出站前经 {@link AlertWebhookTargetRules} 校验目标
 * 地址——scheme 白名单 + 主机解析 + 内网/保留地址拦截（回环/链路本地/私网段/IPv6 ULA），
 * 解析失败同样拒绝；被拒目标记 warn 日志且不发请求。确有内网接收端的部署可经
 * {@code monitoring.alert.webhook.allow-private-network=true} 显式放行。
 * 校验在每次出站前实时执行（allowPrivateNetwork 配置可热更，规则保存时已校验一次）。</p>
 */
@Slf4j
@Service
public class AlertDispatchService {

    private final RestTemplate restTemplate;
    private final boolean allowPrivateNetwork;
    private final AlertWebhookTargetRules.HostResolver resolver;

    public AlertDispatchService(AlertProperties properties) {
        this(buildRestTemplate(), properties.getWebhook().isAllowPrivateNetwork());
    }

    /** 包级测试构造：注入 RestTemplate 桩（解析器为生产 DNS 口径，字面 IP 不触网）。 */
    AlertDispatchService(RestTemplate restTemplate, boolean allowPrivateNetwork) {
        this(restTemplate, allowPrivateNetwork, AlertDispatchService::dnsResolve);
    }

    /** 包级测试构造（离线）：同时注入解析器桩，完全离线覆盖 fail-closed 分支。 */
    AlertDispatchService(RestTemplate restTemplate, boolean allowPrivateNetwork,
                         AlertWebhookTargetRules.HostResolver resolver) {
        this.restTemplate = restTemplate;
        this.allowPrivateNetwork = allowPrivateNetwork;
        this.resolver = resolver;
    }

    private static java.net.InetAddress[] dnsResolve(String host) throws java.net.UnknownHostException {
        return java.net.InetAddress.getAllByName(host);
    }

    private static RestTemplate buildRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(5));
        return new RestTemplate(factory);
    }

    /**
     * 分发触发的告警到出站渠道。
     *
     * @param rule   命中的规则（含渠道类型与配置）
     * @param entry  合成告警条目（入收件箱的同一条）
     * @param actual 命中时的实际指标值（随报文外发便于接收端定位）
     */
    public void dispatch(AlertRule rule, AlertInboxEntry entry, BigDecimal actual) {
        if (AlertRuleRules.ChannelType.WEBHOOK != AlertRuleRules.parseChannelType(rule.getChannelType())) {
            return;
        }
        String url = rule.getChannelConfig();
        if (url == null || url.isBlank()) {
            return;
        }
        // SSRF 校验（fail-closed）：出站前拦截内网/保留目标与不可解析主机
        List<String> errors = AlertWebhookTargetRules.validate(url, allowPrivateNetwork, this::resolve);
        if (!errors.isEmpty()) {
            log.warn("告警规则[{}]出站 Webhook 目标被拒绝 url={} reason={}",
                    rule.getRuleName(), url, String.join("; ", errors));
            return;
        }
        try {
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
        } catch (Exception e) {
            log.warn("告警规则[{}]出站 Webhook 分发失败: {}", rule.getRuleName(), url, e);
        }
    }

    private java.net.InetAddress[] resolve(String host) throws java.net.UnknownHostException {
        java.net.InetAddress[] addresses = resolver.resolve(host);
        if (addresses == null || addresses.length == 0) {
            throw new java.net.UnknownHostException(host);
        }
        return addresses;
    }
}
