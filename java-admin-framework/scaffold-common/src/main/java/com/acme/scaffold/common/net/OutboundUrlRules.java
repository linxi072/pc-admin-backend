package com.acme.scaffold.common.net;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;

/**
 * 出站 HTTP/Webhook URL 安全边界（纯静态规则，无 Spring / 业务模块依赖）。
 *
 * <p>供告警分发（scaffold-monitor）与通知机器人适配器（scaffold-system）共用，
 * 防止用户可控的 URL 触发服务端请求伪造（SSRF）：
 * <ol>
 *   <li>{@link #isValidWebhookUrl(String)}：静态校验协议白名单（http/https）、无凭据、
 *       端口合法、拒绝本机/内网保留主机名及私网/环回/链路本地 IP 字面量；</li>
 *   <li>{@link #isPublicHost(String)}：出站前解析全部 DNS A/AAAA 记录，任一记录非公网即拒绝，
 *       抑制 DNS 重绑定；调用方还应禁用 HTTP 自动跟随重定向。</li>
 * </ol>
 */
public final class OutboundUrlRules {

    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");

    private OutboundUrlRules() {
    }

    /** 静态校验出站地址是否允许；null/空白/畸形均为 false。 */
    public static boolean isValidWebhookUrl(String url) {
        if (url == null || url.isBlank() || url.length() > 2048) {
            return false;
        }
        try {
            URI uri = new URI(url.trim());
            String scheme = uri.getScheme();
            if (scheme == null || !ALLOWED_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT))) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank() || uri.getUserInfo() != null) {
                return false;
            }
            if (uri.getPort() != -1 && (uri.getPort() < 1 || uri.getPort() > 65535)) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            while (lower.endsWith(".")) {
                lower = lower.substring(0, lower.length() - 1);
            }
            if (lower.isEmpty() || lower.equals("localhost") || lower.endsWith(".localhost")
                    || lower.endsWith(".local") || lower.endsWith(".internal")
                    || lower.endsWith(".home.arpa")) {
                return false;
            }
            String literal = lower.startsWith("[") && lower.endsWith("]")
                    ? lower.substring(1, lower.length() - 1) : lower;
            if (isIpLiteral(literal)) {
                try {
                    return isPublicAddress(InetAddress.getByName(literal));
                } catch (UnknownHostException e) {
                    return false;
                }
            }
            return true;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /** 静态校验 + DNS 解析后全部 IP 公网校验；任一不满足即拒绝出站。 */
    public static boolean isSafeToPost(String url) {
        if (!isValidWebhookUrl(url)) {
            return false;
        }
        return isPublicHost(URI.create(url.trim()).getHost());
    }

    /** 解析主机全部 DNS 记录并要求每条记录均为公网地址（防 DNS 重绑定）。 */
    public static boolean isPublicHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                return false;
            }
            for (InetAddress addr : addresses) {
                if (!isPublicAddress(addr)) {
                    return false;
                }
            }
            return true;
        } catch (UnknownHostException e) {
            return false;
        }
    }

    /** 判定解析后的 IP 是否为可出站公网地址；私网/环回/链路本地/保留段一律拒绝。 */
    public static boolean isPublicAddress(InetAddress addr) {
        if (addr == null || addr.isAnyLocalAddress() || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress() || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return false;
        }
        if (addr instanceof Inet6Address v6) {
            byte[] b = v6.getAddress();
            // fc00::/7 唯一本地地址；fe80::/10 链路本地
            if ((b[0] & 0xfe) == 0xfc) {
                return false;
            }
            if ((b[0] & 0xff) == 0xfe && (b[1] & 0xc0) == 0x80) {
                return false;
            }
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                if (b[i] != 0) {
                    mapped = false;
                    break;
                }
            }
            if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
                byte[] v4 = new byte[4];
                System.arraycopy(b, 12, v4, 0, 4);
                return isPublicIpv4(v4);
            }
            return true;
        }
        if (addr instanceof Inet4Address v4) {
            return isPublicIpv4(v4.getAddress());
        }
        return false;
    }

    private static boolean isIpLiteral(String host) {
        if (host.indexOf(':') >= 0) {
            return true;
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            for (int i = 0; i < part.length(); i++) {
                if (part.charAt(i) < '0' || part.charAt(i) > '9') {
                    return false;
                }
            }
            if (Integer.parseInt(part) > 255) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPublicIpv4(byte[] b) {
        int a = b[0] & 0xff;
        int c = b[2] & 0xff;
        if (a == 0 || a == 10 || a == 127 || a >= 224) {
            return false;
        }
        if (a == 100 && (b[1] & 0xff) >= 64 && (b[1] & 0xff) <= 127) {
            return false;
        }
        if (a == 169 && (b[1] & 0xff) == 254) {
            return false;
        }
        if (a == 172 && (b[1] & 0xff) >= 16 && (b[1] & 0xff) <= 31) {
            return false;
        }
        if (a == 192 && ((b[1] & 0xff) == 168
                || ((b[1] & 0xff) == 0 && (c == 0 || c == 2))
                || ((b[1] & 0xff) == 88 && c == 99))) {
            return false;
        }
        if (a == 198 && ((b[1] & 0xff) == 18 || (b[1] & 0xff) == 19)) {
            return false;
        }
        return true;
    }
}
