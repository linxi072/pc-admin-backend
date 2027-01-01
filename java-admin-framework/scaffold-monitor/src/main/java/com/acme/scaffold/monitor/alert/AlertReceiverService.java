package com.acme.scaffold.monitor.alert;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * 告警接收服务：接收 Alertmanager webhook 推送，入库内存收件箱并发布 {@link AlertReceivedEvent}，
 * 供后续转发/通知使用。内存收件箱按 {@link AlertProperties#getInboxCapacity()} 环形裁剪。
 */
@Slf4j
@Service
public class AlertReceiverService {

    private final int capacity;
    private final ApplicationEventPublisher eventPublisher;
    private final ConcurrentLinkedDeque<AlertInboxEntry> inbox = new ConcurrentLinkedDeque<>();
    /** 入箱、裁剪与同 ID 去重须在同一临界区，避免 size()/pollLast() 非原子导致越界或丢失/重复告警。 */
    private final Object inboxLock = new Object();

    public AlertReceiverService(AlertProperties props, ApplicationEventPublisher eventPublisher) {
        // 下限钳 1：容量 <= 0 时裁剪循环会因队列恒空而永不退出（CPU 空转），配置误填不应拖垮接收线程
        this.capacity = Math.max(1, props.getInboxCapacity());
        this.eventPublisher = eventPublisher;
    }

    /**
     * 接收 Alertmanager webhook 推送的告警，返回实际入箱的告警条数。
     * payload 为 null 或 alerts 为空时返回 0（不入库）。
     */
    public int receive(AlertPayload payload) {
        if (payload == null || payload.alerts == null || payload.alerts.isEmpty()) {
            return 0;
        }
        List<AlertInboxEntry> entries = new ArrayList<>(payload.alerts.size());
        for (AlertPayload.Alert a : payload.alerts) {
            // 防御：Alertmanager 或伪造请求可能下发 null 元素，直接入库会在 toEntry 内 NPE 导致 500
            if (a == null) {
                continue;
            }
            AlertInboxEntry e = toEntry(a);
            entries.add(e);
            log.info("ALERT received status={} name={} severity={} summary={}",
                    e.getStatus(), e.getName(), e.getSeverity(), e.getSummary());
        }
        if (entries.isEmpty()) {
            return 0;
        }
        synchronized (inboxLock) {
            for (AlertInboxEntry e : entries) {
                inbox.addFirst(e);
            }
            trimLocked();
        }
        eventPublisher.publishEvent(new AlertReceivedEvent(this, entries));
        return entries.size();
    }

    public List<AlertInboxEntry> inbox() {
        synchronized (inboxLock) {
            return new ArrayList<>(inbox);
        }
    }

    public int inboxSize() {
        synchronized (inboxLock) {
            return inbox.size();
        }
    }

    /**
     * 收件箱实际容量（构造时已按配置钳制，下限 1）——管理端读取条数上限按此自适应，
     * 避免「limit 高于容量」的无意义请求。
     */
    public int capacity() {
        return capacity;
    }

    /**
     * 将规则引擎产出的合成告警注入收件箱（与 Alertmanager 推送共用同一内存收件箱与事件流）。
     *
     * <p>用于告警规则闭环：{@code AlertRuleService} 评估命中后构造 {@link AlertInboxEntry} 经此入箱，
     * 复用既有环形裁剪与 {@link AlertReceivedEvent} 发布逻辑，前端无需区分告警来源。</p>
     *
     * @param entry 合成告警条目；为 null 时直接返回 0（不入箱、不发事件）
     * @return 实际入箱条数（0 或 1）
     */
    public int ingestSynthetic(AlertInboxEntry entry) {
        if (entry == null) {
            return 0;
        }
        synchronized (inboxLock) {
            // 同 ID 重试（如告警 Webhook 失败后回退 firing 边沿再评估）只入箱一次，避免重复告警
            if (entry.getId() != null && inbox.stream().anyMatch(e -> entry.getId().equals(e.getId()))) {
                return 0;
            }
            inbox.addFirst(entry);
            trimLocked();
        }
        eventPublisher.publishEvent(new AlertReceivedEvent(this, List.of(entry)));
        return 1;
    }

    /**
     * 清空收件箱并返回清理条数（管理端「一键清空」与测试复位共用）。
     *
     * <p>只丢弃当前窗口快照，不影响后续接收，也不回放已发布的
     * {@link AlertReceivedEvent}（事件在入箱时即已离开本类）。</p>
     */
    public int clearInbox() {
        synchronized (inboxLock) {
            int cleared = 0;
            while (inbox.pollFirst() != null) {
                cleared++;
            }
            return cleared;
        }
    }

    /** 在 inboxLock 内执行环形裁剪：队尾出队直至不超过容量。 */
    private void trimLocked() {
        while (inbox.size() > capacity && inbox.pollLast() != null) {
            // pollLast 返回 null 表示队列已空，立即退出防死循环
        }
    }

    private AlertInboxEntry toEntry(AlertPayload.Alert a) {
        String name = a.labels != null ? a.labels.get("alertname") : null;
        String severity = a.labels != null ? a.labels.get("severity") : null;
        String instance = a.labels != null ? a.labels.get("instance") : null;
        String summary = a.annotations != null ? a.annotations.get("summary") : null;
        return new AlertInboxEntry(
                UUID.randomUUID().toString(),
                Instant.now(),
                a.status,
                name, severity, summary, instance,
                a.startsAt, a.endsAt);
    }
}
