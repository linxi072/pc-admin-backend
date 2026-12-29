package com.acme.scaffold.security.online;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 心跳节流器：按「用户+设备」维度控制 last_active_at 写库频率。
 *
 * <p><b>为什么需要</b>：在线会话的「最近活跃时间」若每个已认证请求都写库，
 * 高 QPS 下会形成写放大（一个用户 1 秒 10 个请求 = 10 次 UPDATE）。
 * 节流为「每 key 每间隔最多一次」，把写量压到 {@code 在线设备数 / 间隔}。
 *
 * <p><b>内存边界</b>：key 为 {@code userId|deviceId}，条目数上限
 * {@link #MAX_ENTRIES}；超出时先清理「超过 2 个周期未出现」的陈旧条目，
 * 若 2 个周期内突发大量新设备仍超限，则按最早心跳时间强制淘汰至上限
 * （排除本次写入 key），保证 Map 在任意突发下都不会无界增长。
 * 淘汰仅导致对应 key 多写一次库，不影响正确性。
 *
 * <p>线程安全：按 key 使用 {@link ConcurrentHashMap#compute} 原子判定并更新时间戳，
 * 避免「先查后写」竞态导致同间隔内并发请求重复写库。
 */
public final class HeartbeatThrottle {

    /** 条目数上限，超出触发一次陈旧清理。 */
    public static final int MAX_ENTRIES = 10_000;

    private final long intervalMillis;
    private final Map<String, Long> lastBeat = new ConcurrentHashMap<>();

    public HeartbeatThrottle(long intervalMillis) {
        this.intervalMillis = Math.max(intervalMillis, 1_000L);
    }

    /**
     * 尝试获取一次心跳配额：距上次不足一个间隔返回 false（跳过写库），
     * 否则记录本次时间并返回 true。
     */
    public boolean tryAcquire(String key, long nowMillis) {
        AtomicBoolean acquired = new AtomicBoolean(false);
        lastBeat.compute(key, (k, prev) -> {
            if (prev != null && nowMillis - prev < intervalMillis) {
                return prev;
            }
            acquired.set(true);
            return nowMillis;
        });
        if (acquired.get() && lastBeat.size() > MAX_ENTRIES) {
            purge(nowMillis);
            if (lastBeat.size() > MAX_ENTRIES) {
                evictOldest(key);
            }
        }
        return acquired.get();
    }

    /** 清理超过 2 个周期未出现的陈旧条目，返回清理条数。 */
    public int purge(long nowMillis) {
        int before = lastBeat.size();
        lastBeat.entrySet().removeIf(e -> nowMillis - e.getValue() >= intervalMillis * 2);
        return before - lastBeat.size();
    }

    /** 突发新 key 场景下按最早心跳时间强制淘汰至容量上限（保留本次写入 key）。 */
    private void evictOldest(String currentKey) {
        int excess = lastBeat.size() - MAX_ENTRIES;
        if (excess <= 0) {
            return;
        }
        List<Map.Entry<String, Long>> candidates = new ArrayList<>(lastBeat.entrySet());
        candidates.removeIf(e -> currentKey.equals(e.getKey()));
        candidates.sort(Map.Entry.comparingByValue());
        for (int i = 0; i < excess && i < candidates.size(); i++) {
            lastBeat.remove(candidates.get(i).getKey(), candidates.get(i).getValue());
        }
    }

    /** 当前跟踪的 key 数（测试与监控用）。 */
    public int size() {
        return lastBeat.size();
    }
}
