package com.acme.scaffold.security.ratelimit;

import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存固定窗口限流器：按 key（如客户端 IP）统计窗口内的请求数，超过阈值拒绝。
 *
 * <p>特点：
 * <ul>
 *   <li>固定窗口（窗口起点对齐到 epoch 秒），实现简单、无锁竞争（CAS 自增）；</li>
 *   <li>与 Spring 解耦，核心 {@link #tryAcquire(String, int, int, long)} 接受外部时钟，便于离线单测；</li>
 *   <li>单实例有效；多实例部署应由 {@link RedisRateLimiter} 共享计数（保持 key 维度一致）；</li>
 *   <li>桶数受 {@link #MAX_BUCKETS} 约束，超出时清理过期窗口桶并按窗口起点淘汰最旧桶，
 *       防止海量随机 IP 请求导致无界内存增长。</li>
 * </ul>
 *
 * <p>作为分布式限流器的本地兜底：Redis 不可用时 {@link RedisRateLimiter} 回落到本实现，
 * 保证限流本身不成为可用性瓶颈（代价是多实例下计数不共享）。
 *
 * <p>本类不标注 {@code @Component}：其 Bean 由 {@link RateLimitConfig#inMemoryRateLimiter()} 显式注册，
 * 避免在组件扫描下与 {@code @Bean} 定义产生重复 Bean 定义。
 */
public class InMemoryRateLimiter implements RateLimiter {

    /** 桶数硬上限，超出时优先清理过期窗口，仍超限则淘汰窗口起点最早的桶。 */
    public static final int MAX_BUCKETS = 20_000;

    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    /**
     * 尝试获取一个配额。窗口内未超阈值返回 true 且计数 +1；超阈值返回 false（不计数）。
     * 自动按当前系统时钟判定窗口。
     */
    @Override
    public boolean tryAcquire(String key, int max, int windowSeconds) {
        return tryAcquire(key, max, windowSeconds, System.currentTimeMillis());
    }

    /**
     * 受控时钟版本（供测试注入固定时间）。窗口起点对齐到 {@code windowSeconds} 的整数倍（毫秒）。
     */
    @Override
    public boolean tryAcquire(String key, int max, int windowSeconds, long nowMillis) {
        // 非法注解配置（非正窗口/阈值）应保守拒绝，而非在取模处抛 ArithmeticException 变成 500
        if (key == null || max <= 0 || windowSeconds <= 0) {
            return false;
        }
        long windowMillis = (long) windowSeconds * 1000L;
        long windowStart = nowMillis - (nowMillis % windowMillis);
        Bucket bucket = buckets.computeIfAbsent(key, k -> new Bucket(windowStart, 0));
        if (bucket.windowStart != windowStart) {
            // 进入新窗口：重置计数（即便并发也仅首个进入新窗口的线程重置，其余走旧桶的 CAS 重试）
            Bucket fresh = new Bucket(windowStart, 0);
            bucket = buckets.compute(key, (k, old) ->
                    (old != null && old.windowStart == windowStart) ? old : fresh);
        }
        // 自旋 CAS 自增，超过阈值则回退
        for (int attempt = 0; attempt < 3; attempt++) {
            Bucket cur = buckets.get(key);
            if (cur == null || cur.windowStart != windowStart) {
                cur = buckets.compute(key, (k, old) ->
                        (old != null && old.windowStart == windowStart) ? old : new Bucket(windowStart, 0));
            }
            if (cur.count >= max) {
                return false;
            }
            Bucket updated = new Bucket(windowStart, cur.count + 1);
            if (buckets.replace(key, cur, updated)) {
                purgeIfNeeded(key, nowMillis, windowMillis);
                return true;
            }
        }
        return false;
    }

    /** 当前某 key 的窗口计数（观测/测试用）。 */
    @Override
    public int currentCount(String key) {
        Bucket b = buckets.get(key);
        return b == null ? 0 : b.count;
    }

    /** 当前保有的窗口桶数（观测/测试用）。 */
    public int bucketCount() {
        return buckets.size();
    }

    private void purgeIfNeeded(String activeKey, long nowMillis, long windowMillis) {
        if (buckets.size() <= MAX_BUCKETS) {
            return;
        }
        buckets.entrySet().removeIf(e -> !e.getKey().equals(activeKey)
                && e.getValue().windowStart < nowMillis - windowMillis);
        if (buckets.size() <= MAX_BUCKETS) {
            return;
        }
        int excess = buckets.size() - MAX_BUCKETS;
        buckets.entrySet().stream()
                .filter(e -> !e.getKey().equals(activeKey))
                .sorted(Comparator.comparingLong((Map.Entry<String, Bucket> e) -> e.getValue().windowStart))
                .limit(excess)
                .toList()
                .forEach(e -> buckets.remove(e.getKey(), e.getValue()));
    }

    private record Bucket(long windowStart, int count) {
    }
}
