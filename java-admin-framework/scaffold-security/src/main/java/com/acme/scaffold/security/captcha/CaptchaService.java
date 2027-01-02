package com.acme.scaffold.security.captcha;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Service;

/**
 * 登录验证码服务：生成「四则运算题」验证码（加 / 减 / 乘 / 除，运算符集合可配置），
 * token→答案 存放于内存（单次有效、带过期）。
 *
 * <p>设计要点：
 * <ul>
 *   <li>token 为一次性：任意一次校验后即销毁（含错误答案），重放或暴力猜测均无效；</li>
 *   <li>带过期时间（{@link CaptchaProperties#getExpireSeconds()}）；</li>
 *   <li>纯内存存储，适用于单实例；多实例部署可替换为 Redis（按 token 维度共享）；</li>
 *   <li>出题与计分委托 {@link ArithmeticRules} 纯函数：减法保证非负、除法保证整除，与 Spring 解耦便于离线单测。</li>
 * </ul>
 */
@Service
public class CaptchaService {

    private static final int DEFAULT_MAX_PENDING = 10000;
    private static final long PURGE_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);

    private final CaptchaProperties props;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Entry> store = new ConcurrentHashMap<>();
    private final AtomicLong lastPurgeNanos = new AtomicLong();

    public CaptchaService(CaptchaProperties props) {
        this.props = props;
    }

    /** 生成结果：token 与问题对外暴露，answer 仅内部用于校验；operator 用于观测与日志。 */
    public record Captcha(String token, String question, int answer, ArithmeticRules.Operator operator) {
    }

    /** 对外视图：仅含 token 与问题，绝不泄露答案。 */
    public record CaptchaView(String token, String question) {
    }

    public Captcha generate() {
        purgeExpiredIfDue();
        evictOldestIfFull();
        ArithmeticRules.Problem p = ArithmeticRules.draw(
                random, props.getMaxNumber(), props.getMulMaxNumber(), props.getOperators());
        String token = UUID.randomUUID().toString().replace("-", "");
        store.put(token, new Entry(p.answer(), Instant.now().plusSeconds(props.getExpireSeconds())));
        return new Captcha(token, p.question(), p.answer(), p.op());
    }

    /** 清理已过期条目；匿名生成端点高频调用时按时间窗节流，避免每次全表扫描。 */
    void purgeExpired() {
        Instant now = Instant.now();
        store.entrySet().removeIf(e -> !e.getValue().expireAt().isAfter(now));
    }

    private void purgeExpiredIfDue() {
        long now = System.nanoTime();
        long prev = lastPurgeNanos.get();
        if (now - prev < PURGE_INTERVAL_NANOS || !lastPurgeNanos.compareAndSet(prev, now)) {
            return;
        }
        purgeExpired();
    }

    /** 达上限时按过期时间淘汰超额的最早条目，保证并发生成下匿名端点也无法无限占用堆内存。 */
    private void evictOldestIfFull() {
        int limit = props.getMaxPending() > 0 ? props.getMaxPending() : DEFAULT_MAX_PENDING;
        int excess = store.size() - limit + 1;
        if (excess <= 0) {
            return;
        }
        List<Map.Entry<String, Entry>> candidates = new ArrayList<>(store.entrySet());
        candidates.sort(Comparator.comparing(e -> e.getValue().expireAt()));
        for (int i = 0; i < Math.min(excess, candidates.size()); i++) {
            store.remove(candidates.get(i).getKey());
        }
    }

    /**
     * 校验验证码：token 缺失 / 答案缺失 / 不存在 / 已过期 / 不匹配 均返回 false。
     * 无论答案是否正确，校验都会立即销毁 token（单次有效，防止重放与暴力猜测）。
     */
    public boolean verify(String token, String answer) {
        if (token == null || answer == null || answer.isBlank()) {
            return false;
        }
        Entry entry = store.remove(token);
        if (entry == null) {
            return false;
        }
        if (entry.expireAt().isBefore(Instant.now())) {
            return false;
        }
        try {
            return Integer.parseInt(answer.trim()) == entry.answer();
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /** 当前未过期、未消费验证码数量（运维/测试观测用）。 */
    public int pendingCount() {
        purgeExpired();
        return store.size();
    }

    private record Entry(int answer, Instant expireAt) {
    }
}
