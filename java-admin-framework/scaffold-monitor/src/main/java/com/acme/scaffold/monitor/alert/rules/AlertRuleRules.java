package com.acme.scaffold.monitor.alert.rules;

import com.acme.scaffold.monitor.alert.AlertInboxEntry;
import com.acme.scaffold.monitor.entity.AlertRuleDO;

import java.math.BigDecimal;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 告警规则纯函数规则：指标键 / 比较符 / 严重度 / 渠道枚举，阈值比较、配置校验、合成告警构造。
 *
 * <p>无副作用、不依赖 Spring 上下文，可直接离线单测；供
 * {@code com.acme.scaffold.monitor.alert.service.AlertRuleService}（编排）复用，
 * 保证「怎么比」「怎么校验」「怎么合成告警」口径单一来源。与 {@link AlertInboxRules} 一致，
 * 全部为 {@code public static} 纯函数。</p>
 *
 * <p><b>告警状态语义</b>：规则触发产生的合成告警统一置为 {@value #STATUS_FIRING}，
 * instance 标 {@code rules-engine}，便于与 Alertmanager 推送的告警在收件箱中共存区分。</p>
 */
public final class AlertRuleRules {

    /** 合成告警状态：规则引擎产生的告警恒为 firing（无独立 resolved 状态，由收件箱留存即可）。 */
    public static final String STATUS_FIRING = "firing";

    /** WEBHOOK 出站允许的协议白名单。 */
    private static final Set<String> ALLOWED_WEBHOOK_SCHEMES = Set.of("http", "https");

    private AlertRuleRules() {
    }

    // ---------------- 枚举 ----------------

    /** 可监控指标键：code 为采样器产出 Map 的 key，unit 为展示单位。 */
    public enum MetricKey {
        CPU_USAGE("cpuUsage", "%"),
        MEMORY_USAGE("memoryUsage", "%"),
        DISK_USAGE("diskUsage", "%"),
        THREAD_COUNT("threadCount", "个"),
        NPLUS1_COUNT("nPlus1Count", "个"),
        ONLINE_USERS("onlineUsers", "人"),
        ERROR_LOG_COUNT("errorLogCount", "条");

        private final String code;
        private final String unit;

        MetricKey(String code, String unit) {
            this.code = code;
            this.unit = unit;
        }

        public String code() {
            return code;
        }

        public String unit() {
            return unit;
        }
    }

    /** 阈值比较符。 */
    public enum Comparator {
        GT, GE, LT, LE, EQ, NE
    }

    /** 告警严重度（同时作为收件箱 severity label）。 */
    public enum Severity {
        CRITICAL, WARNING, INFO
    }

    /** 触发渠道类型。 */
    public enum ChannelType {
        INBOX, WEBHOOK
    }

    // ---------------- 解析（容错：非法/空返回 null） ----------------

    public static MetricKey parseMetricKey(String s) {
        if (isBlank(s)) {
            return null;
        }
        try {
            return MetricKey.valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static Comparator parseComparator(String s) {
        if (isBlank(s)) {
            return null;
        }
        try {
            return Comparator.valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static Severity parseSeverity(String s) {
        if (isBlank(s)) {
            return null;
        }
        try {
            return Severity.valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static ChannelType parseChannelType(String s) {
        if (isBlank(s)) {
            return null;
        }
        try {
            return ChannelType.valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ---------------- 阈值比较（纯函数） ----------------

    /**
     * 比较 actual 与 threshold：按 comparator 关系判定是否超阈。
     * 任一参数为 null 返回 false（不触发），避免采样缺失或配置错误误报。
     */
    public static boolean compare(BigDecimal actual, Comparator comparator, BigDecimal threshold) {
        if (actual == null || comparator == null || threshold == null) {
            return false;
        }
        int c = actual.compareTo(threshold);
        return switch (comparator) {
            case GT -> c > 0;
            case GE -> c >= 0;
            case LT -> c < 0;
            case LE -> c <= 0;
            case EQ -> c == 0;
            case NE -> c != 0;
        };
    }

    // ---------------- 配置校验（返回错误列表，空表示通过） ----------------

    /**
     * 校验规则配置，返回错误列表（空表示通过）。
     * 仅做字段级静态校验，不触达存储（存储可用性与去重由服务层负责）。
     */
    public static List<String> validate(AlertRuleDO rule) {
        List<String> errors = new ArrayList<>();
        if (rule == null) {
            errors.add("规则对象不能为空");
            return errors;
        }
        if (isBlank(rule.getRuleName())) {
            errors.add("规则名称(ruleName)不能为空");
        }
        if (parseMetricKey(rule.getMetricKey()) == null) {
            errors.add("指标类型(metricKey)非法");
        }
        if (parseComparator(rule.getComparator()) == null) {
            errors.add("比较符(comparator)非法");
        }
        if (rule.getThreshold() == null) {
            errors.add("阈值(threshold)不能为空");
        }
        if (parseSeverity(rule.getSeverity()) == null) {
            errors.add("严重度(severity)非法");
        }
        if (parseChannelType(rule.getChannelType()) == null) {
            errors.add("渠道类型(channelType)非法");
        }
        if (rule.getConsecutiveCount() == null || rule.getConsecutiveCount() < 1) {
            errors.add("连续触发次数(consecutiveCount)必须 >= 1");
        }
        if (rule.getForDurationSec() == null || rule.getForDurationSec() < 0) {
            errors.add("持续时长(forDurationSec)不能为负");
        }
        if (ChannelType.WEBHOOK == parseChannelType(rule.getChannelType())) {
            if (isBlank(rule.getChannelConfig())) {
                errors.add("WEBHOOK 渠道必须配置 channelConfig");
            } else if (!isValidWebhookUrl(rule.getChannelConfig())) {
                errors.add("WEBHOOK 地址(channelConfig)必须为无凭据的公网 http/https URL");
            }
        }
        return errors;
    }

    // ---------------- Webhook 出站安全边界（SSRF 防护） ----------------

    /**
     * 静态校验 WEBHOOK 地址：仅允许无用户凭据的 http/https URL，拒绝本机/内网保留主机名
     * 与私网/环回/链路本地 IP 字面量。DNS 解析后的公网校验在分发时由
     * {@code AlertDispatchService} 追加，防止 DNS 重绑定。
     */
    public static boolean isValidWebhookUrl(String url) {
        if (isBlank(url) || url.length() > 2048) {
            return false;
        }
        try {
            URI uri = new URI(url.trim());
            String scheme = uri.getScheme();
            if (scheme == null || !ALLOWED_WEBHOOK_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT))) {
                return false;
            }
            String host = uri.getHost();
            if (isBlank(host) || uri.getUserInfo() != null) {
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

    // ---------------- 合成告警构造 ----------------

    /**
     * 由触发中的规则构造一条合成告警条目，进入既有收件箱（复用
     * {@code AlertReceiverService#ingestSynthetic}）。
     * status=firing、instance=rules-engine，severity 取规则配置（缺省 WARNING），
     * summary 携带指标当前值与阈值关系，便于排障直接定位。
     */
    public static AlertInboxEntry buildEntry(AlertRuleDO rule, BigDecimal actual, Instant now) {
        String displayName = safe(rule.getRuleName(), "未命名规则");
        String severity = safe(rule.getSeverity(), Severity.WARNING.name());
        String metricLabel = safe(rule.getMetricKey(), "?");
        String unit = unitOf(rule.getMetricKey());
        String symbol = symbol(parseComparator(rule.getComparator()));
        String summary = String.format("规则「%s」触发：指标 %s 当前值 %s%s %s 阈值 %s%s",
                displayName, metricLabel, actual, unit, symbol, rule.getThreshold(), unit);
        return new AlertInboxEntry(
                UUID.randomUUID().toString(),
                now,
                STATUS_FIRING,
                "[规则] " + displayName,
                severity,
                summary,
                "rules-engine",
                null,
                null);
    }

    private static String symbol(Comparator c) {
        if (c == null) {
            return "";
        }
        return switch (c) {
            case GT -> ">";
            case GE -> ">=";
            case LT -> "<";
            case LE -> "<=";
            case EQ -> "==";
            case NE -> "!=";
        };
    }

    private static String unitOf(String metricKey) {
        MetricKey mk = parseMetricKey(metricKey);
        return mk == null ? "" : mk.unit();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String safe(String s, String fallback) {
        return isBlank(s) ? fallback : s;
    }
}
