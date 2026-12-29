package com.acme.scaffold.observability.export;

import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;

/**
 * 零依赖 OTLP/HTTP span 导出器（不使用官方 opentelemetry-sdk，以兼容离线构建）。
 *
 * <p>通过 JDK 内置 {@link HttpClient} 将 span 以 OTLP/HTTP JSON 推送到 Collector
 * （Jaeger / Tempo / OTel Collector）。默认关闭（{@code observability.otlp.enabled=false}）；
 * 开启后需配置 Collector 端点。</p>
 *
 * <p><b>请求链路隔离</b>：导出通过有界队列 + 单一守护线程异步发送，HTTP 请求线程仅执行
 * {@code queue.offer}（非阻塞），避免 Collector 慢/不可达时每个请求在过滤器 finally 中同步
 * 等待至超时并打满 Tomcat 线程池。队列满时丢弃批次并计数；连续失败按指数退避（上限 5s）
 * 降低对故障 Collector 的重试压力。导出失败仅记录日志，绝不抛异常影响主请求链路。</p>
 */
@Slf4j
public class OtlpSpanExporter implements SpanExporter {

    /** 排队等待导出的最大批次数（每批通常对应 1 个 HTTP 请求的 server span）。 */
    public static final int MAX_PENDING_BATCHES = 512;
    private static final long MAX_BACKOFF_MILLIS = 5_000L;

    private final boolean enabled;
    private final String endpoint;
    private final String serviceName;
    private final int timeoutMillis;
    private final HttpClient httpClient;
    private final BlockingQueue<List<OtlpSpan>> queue = new ArrayBlockingQueue<>(MAX_PENDING_BATCHES);
    private final AtomicBoolean workerStarted = new AtomicBoolean(false);
    private final AtomicLong droppedBatches = new AtomicLong();
    private volatile Thread worker;
    // 仅由单一 worker 线程读写
    private int consecutiveFailures;

    public OtlpSpanExporter(boolean enabled, String endpoint, String serviceName, int timeoutMillis) {
        this.enabled = enabled;
        this.endpoint = endpoint;
        this.serviceName = serviceName;
        this.timeoutMillis = Math.max(timeoutMillis, 100);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(this.timeoutMillis))
                .build();
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public void export(List<OtlpSpan> spans) {
        if (!enabled || spans == null || spans.isEmpty()) {
            return;
        }
        ensureWorker();
        if (!queue.offer(List.copyOf(spans))) {
            long dropped = droppedBatches.incrementAndGet();
            if (dropped == 1 || dropped % 100 == 0) {
                log.warn("OTLP 导出队列已满，丢弃 span 批次（累计 {}）", dropped);
            }
        }
    }

    /** 当前排队中的批次数（观测/测试用）。 */
    public int pendingBatches() {
        return queue.size();
    }

    /** 因队列满累计丢弃的批次数（观测/测试用）。 */
    public long droppedBatches() {
        return droppedBatches.get();
    }

    /** 容器关闭时中断导出线程，避免残留守护线程。 */
    @PreDestroy
    public void shutdown() {
        Thread t = worker;
        if (t != null) {
            t.interrupt();
        }
    }

    private void ensureWorker() {
        if (workerStarted.compareAndSet(false, true)) {
            Thread t = new Thread(this::drain, "otlp-span-exporter");
            t.setDaemon(true);
            worker = t;
            t.start();
        }
    }

    private void drain() {
        while (!Thread.currentThread().isInterrupted()) {
            List<OtlpSpan> batch;
            try {
                batch = queue.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (send(batch)) {
                consecutiveFailures = 0;
            } else {
                consecutiveFailures++;
                long backoff = Math.min(MAX_BACKOFF_MILLIS, 100L * (1L << Math.min(consecutiveFailures - 1, 6)));
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private boolean send(List<OtlpSpan> spans) {
        try {
            String body = OtlpSpanSerializer.toJson(spans, serviceName);
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofMillis(timeoutMillis))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<Void> resp = httpClient.send(req, HttpResponse.BodyHandlers.discarding());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                log.warn("OTLP span 导出返回非 2xx 状态：{}（endpoint={}）", resp.statusCode(), endpoint);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("OTLP span 导出失败（endpoint={}）：{}", endpoint, e.getMessage());
            return false;
        }
    }
}
