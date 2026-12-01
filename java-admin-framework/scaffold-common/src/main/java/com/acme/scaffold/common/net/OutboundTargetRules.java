package com.acme.scaffold.common.net;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 服务端出站 Webhook 目标地址校验（SSRF 防护共享规则）。
 *
 * <p><b>为什么需要</b>：凡是「按配置/消息携带的任意 URL 发起服务端出站 POST」的链路
 * （告警规则出站 {@code AlertDispatchService}、通知 Webhook/机器人渠道
 * {@code RestTemplateWebhookClient} 等）都面临同一暴露面——若不校验，一个被攻陷的
 * 管理员会话（或配置录入失误、消息伪造）可把出站地址指向 {@code 127.0.0.1}/
 * {@code 169.254.169.254}（云元数据）/{@code 10.x} 等内网目标，让服务端充当 SSRF
 * 跳板探测内网。各出站链路共用本类，口径一致。</p>
 *
 * <p><b>校验口径</b>（fail-closed）：scheme 白名单（http/https）→ host 可解析 →
 * 解析出的<b>每个</b>地址均非内网/保留段（回环、链路本地、站点本地、IPv4 私有三段、
 * IPv6 ULA fc00::/7、任意地址、组播）；任一步失败即拒绝。
 * DNS 解析经 {@link HostResolver} 注入——生产用 {@link InetAddress#getAllByName(String)}，
 * 单测注入桩；解析失败按「不可判定」拒绝（与防重放缓存饱和 fail-closed 同姿态）。</p>
 *
 * <p><b>逃生口</b>：{@code allowPrivateNetwork=true}（各域自己的配置开关，如
 * {@code monitoring.alert.webhook.allow-private-network} / {@code app.notifications.webhook.allow-private-network}）
 * 时跳过内网判定——面向确有内网 Webhook 接收端（如内网机器人网关）的部署，
 * 由运维显式开启并自行承担网络边界责任。</p>
 */
public final class OutboundTargetRules {

    /** 主机名解析端口（可注入以便单测离线）。 */
    @FunctionalInterface
    public interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private static final HostResolver DNS_RESOLVER = InetAddress::getAllByName;

    private OutboundTargetRules() {
    }

    /** 生产口径：真实 DNS 解析。 */
    public static List<String> validate(String url, boolean allowPrivateNetwork) {
        return validate(url, allowPrivateNetwork, DNS_RESOLVER);
    }

    /**
     * 校验出站目标地址，返回错误列表（空列表表示通过）。
     *
     * @param url                 Webhook 地址（保存时可能为空串——由调用方先行判空）
     * @param allowPrivateNetwork 是否放行内网/保留地址
     * @param resolver            主机名 → 全部地址解析器（单测注入桩）
     */
    public static List<String> validate(String url, boolean allowPrivateNetwork, HostResolver resolver) {
        List<String> errors = new ArrayList<>();
        if (url == null || url.isBlank()) {
            errors.add("Webhook 地址不能为空");
            return errors;
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            errors.add("Webhook 地址不是合法 URI");
            return errors;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            errors.add("Webhook 地址仅支持 http/https 协议");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            errors.add("Webhook 地址缺少主机名");
            return errors;
        }
        if (allowPrivateNetwork) {
            return errors; // 显式放行：跳过内网判定（含解析）
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException e) {
            errors.add("Webhook 主机无法解析（fail-closed）：按不可判定目标拒绝");
            return errors;
        }
        if (addresses == null || addresses.length == 0) {
            errors.add("Webhook 主机未解析出任何地址（fail-closed）");
            return errors;
        }
        for (InetAddress address : addresses) {
            if (isPrivateAddress(address)) {
                errors.add("Webhook 地址解析到内网/保留地址 " + address.getHostAddress()
                        + "（回环/链路本地/私网段/IPv6 ULA 不可出站；"
                        + "确有内网接收端请开启所在域的 allow-private-network 开关）");
            }
        }
        return errors;
    }

    /**
     * 单地址内网/保留判定：回环、任意地址、链路本地、站点本地（IPv4 私有三段 + fec0::/10）、
     * IPv6 ULA（fc00::/7）、组播均视为不可出站目标。
     */
    static boolean isPrivateAddress(InetAddress address) {
        if (address.isLoopbackAddress() || address.isAnyLocalAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        if (address instanceof Inet6Address) {
            byte first = address.getAddress()[0];
            return (first & 0xfe) == 0xfc; // fc00::/7 unique local
        }
        return false;
    }
}
