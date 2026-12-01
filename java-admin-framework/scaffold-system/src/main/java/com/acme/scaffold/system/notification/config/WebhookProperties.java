package com.acme.scaffold.system.notification.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Webhook 渠道配置：{@code app.notifications.webhook.*}。
 *
 * <ul>
 *   <li>{@code enabled}：是否允许外发（默认 false，缺省关闭避免误发）；</li>
 *   <li>{@code default-url}：消息未显式带 url 时的兜底地址；</li>
 *   <li>{@code signing-key}：HMAC-SHA256 签名密钥（M18）。<b>配置即启用</b>外发签名，
 *       报文经 {@code X-Webhook-Signature}/{@code X-Webhook-Timestamp}/{@code X-Webhook-Nonce}
 *       三头签名防篡改与重放；留空不签名（向下兼容明文透传）；</li>
 *   <li>{@code secret}：<b>已废弃（legacy）</b>。原明文透传为报文 {@code secret} 字段的做法不安全，
 *       新接入请改用 {@code signing-key} 签名；保留仅为兼容既有接收方，后续版本将移除；</li>
 *   <li>{@code timeout-ms} / {@code connect-timeout-ms}：读写 / 连接超时；</li>
 *   <li>{@code allow-private-network}：是否放行出站目标为内网/保留地址（回环/链路本地/
 *       私网段/IPv6 ULA）。默认 false（fail-closed）：防止消息携带或配置的 Webhook 地址
 *       被用作 SSRF 跳板探测内网，与告警出站共用 {@code OutboundTargetRules} 口径；
 *       确有内网接收端的部署可显式开启，网络边界责任自负。</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "app.notifications.webhook")
public class WebhookProperties {

    private boolean enabled = false;
    private String defaultUrl;
    private String signingKey;
    private String secret;
    private int timeoutMs = 5000;
    private int connectTimeoutMs = 2000;
    private boolean allowPrivateNetwork = false;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getDefaultUrl() {
        return defaultUrl;
    }

    public void setDefaultUrl(String defaultUrl) {
        this.defaultUrl = defaultUrl;
    }

    public String getSigningKey() {
        return signingKey;
    }

    public void setSigningKey(String signingKey) {
        this.signingKey = signingKey;
    }

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public boolean isAllowPrivateNetwork() {
        return allowPrivateNetwork;
    }

    public void setAllowPrivateNetwork(boolean allowPrivateNetwork) {
        this.allowPrivateNetwork = allowPrivateNetwork;
    }
}
