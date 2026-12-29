package com.acme.scaffold.security.antireplay;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;

/**
 * nonce 去重服务：内存维护「已使用 nonce → 过期时刻」映射，识别重放请求。
 *
 * <p>设计要点：
 * <ul>
 *   <li>nonce 在 {@code ttlSeconds} 内视为已占用，重复提交直接判为重放；</li>
 *   <li>超过 TTL 后允许 reuse（被惰性清理）；</li>
 *   <li>缓存达到上限时先惰性清理已过期条目，TTL 内突发仍超限则按最早过期时间强制淘汰，
 *       保证缓存规模始终不超过 {@code maxSize}；</li>
 *   <li>纯内存存储，适用于单实例；多实例部署建议替换为 Redis（按 nonce 维度共享）。</li>
 * </ul>
 * 算法与 Spring 解耦，便于离线单测。
 */
@Service
public class ReplayNonceService {

    private final ConcurrentHashMap<String, Long> seen = new ConcurrentHashMap<>();
    private final int ttlSeconds;
    private final int maxSize;

    public ReplayNonceService(AntiReplayProperties props) {
        this.ttlSeconds = props.getNonceTtlSeconds();
        this.maxSize = Math.max(1, props.getMaxNonceCacheSize());
    }

    public boolean isReplay(String nonce) {
        return isReplay(nonce, System.currentTimeMillis());
    }

    /**
     * 判断 nonce 是否为重放。
     *
     * @param nonce 客户端提交的一次性随机数
     * @param now   当前毫秒时间戳（注入以便测试）
     * @return true 表示命中已使用记录（重放），false 表示放行（首次或已过期）
     */
    boolean isReplay(String nonce, long now) {
        if (nonce == null || nonce.isBlank()) {
            return false;
        }
        long expireAt = now + (long) ttlSeconds * 1000L;
        // 原子占位：并发提交同一 nonce 时，只有一个线程能成功写入，其余视为重放。
        Long previous = seen.putIfAbsent(nonce, expireAt);
        if (previous != null) {
            if (previous > now) {
                // 仍在 TTL 内，判定为重放
                return true;
            }
            // 已过期：原子替换并放行（replace 仅在旧值未变时生效，避免覆盖并发写入的新鲜记录）
            if (seen.replace(nonce, previous, expireAt)) {
                return false;
            }
            // 替换失败说明并发方已刷新为新鲜记录，按重放处理
            return true;
        }
        evictIfNeeded(nonce, now);
        return false;
    }

    /** 当前占用的 nonce 数（测试与监控用）。 */
    public int size() {
        return seen.size();
    }

    private void evictIfNeeded(String nonce, long now) {
        if (seen.size() <= maxSize) {
            return;
        }
        seen.entrySet().removeIf(e -> e.getValue() < now);
        if (seen.size() <= maxSize) {
            return;
        }
        // TTL 内突发：优先淘汰最早过期的历史 nonce，且不淘汰本次刚写入的 nonce。
        int excess = seen.size() - maxSize;
        seen.entrySet().stream()
                .filter(e -> !e.getKey().equals(nonce))
                .sorted(Map.Entry.comparingByValue())
                .limit(excess)
                .toList()
                .forEach(e -> seen.remove(e.getKey(), e.getValue()));
    }
}
