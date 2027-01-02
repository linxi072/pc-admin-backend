package com.acme.scaffold.monitor.alert.service;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.monitor.alert.AlertInboxEntry;
import com.acme.scaffold.monitor.alert.AlertReceiverService;
import com.acme.scaffold.monitor.alert.rules.AlertRuleRules;
import com.acme.scaffold.monitor.dto.AlertRuleCreateRequest;
import com.acme.scaffold.monitor.dto.AlertRuleUpdateRequest;
import com.acme.scaffold.monitor.dto.AlertRuleView;
import com.acme.scaffold.monitor.entity.AlertRuleDO;
import java.math.BigDecimal;
import java.time.Duration;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 告警规则服务：CRUD 编排 + 周期评估引擎。
 *
 * <p><b>CRUD</b>：委托 {@link AlertRuleStore} 持久化，创建/更新前经
 * {@link AlertRuleRules#validate} 统一校验（字段错误以 {@code 400} 返回）。</p>
 *
 * <p><b>评估引擎</b>（{@link #evaluateTick}）：加载全部已启用规则，逐条采样指标 →
 * 阈值比较 → 边沿触发。为抑制「持续超阈时每周期重复灌入收件箱」，采用进程内
 * {@code BreachState} 记录连续超阈次数与首超时间，仅在「满足持续时长 + 连续次数 + 当前未 firing」
 * 三者齐备时触发一次，指标恢复正常后自动解除 firing 状态。</p>
 *
 * <p>触发动作：构造合成告警经 {@link AlertReceiverService#ingestSynthetic} 入既有收件箱
 * （与 Alertmanager 推送共用），并按渠道配置可选地出站 Webhook（{@link AlertDispatchService}）。</p>
 */
@Slf4j
@Service
public class AlertRuleService {

    private final AlertRuleStore store;
    private final MetricSampler sampler;
    private final AlertReceiverService receiver;
    private final AlertDispatchService dispatcher;

    /** 规则触发状态（进程内，重启丢失；仅用于边沿触发去重，不影响规则持久化）。 */
    private final Map<Long, BreachState> breachState = new ConcurrentHashMap<>();

    /** 规则配置变更与边沿状态迁移的共同锁；stateEpoch 仅在锁内读写。 */
    private final Object stateLock = new Object();
    private long stateEpoch = 0L;

    public AlertRuleService(AlertRuleStore store, MetricSampler sampler,
                            AlertReceiverService receiver, AlertDispatchService dispatcher) {
        this.store = store;
        this.sampler = sampler;
        this.receiver = receiver;
        this.dispatcher = dispatcher;
    }

    // ---------------- CRUD ----------------

    public List<AlertRuleView> list() {
        return store.findAll().stream().map(AlertRuleView::of).toList();
    }

    public AlertRuleView get(Long id) {
        AlertRuleDO d = store.findById(id);
        if (d == null) {
            throw BusinessException.badRequest("告警规则不存在: " + id);
        }
        return AlertRuleView.of(d);
    }

    public AlertRuleView create(AlertRuleCreateRequest req) {
        AlertRuleDO d = toDO(req);
        List<String> errs = AlertRuleRules.validate(d);
        if (!errs.isEmpty()) {
            throw BusinessException.badRequest(String.join("; ", errs));
        }
        store.insert(d);
        return AlertRuleView.of(d);
    }

    public AlertRuleView update(Long id, AlertRuleUpdateRequest req) {
        AlertRuleDO existing = store.findById(id);
        if (existing == null) {
            throw BusinessException.badRequest("告警规则不存在: " + id);
        }
        apply(existing, req);
        List<String> errs = AlertRuleRules.validate(existing);
        if (!errs.isEmpty()) {
            throw BusinessException.badRequest(String.join("; ", errs));
        }
        // 持久化前先失效一次：立即阻断采样中持有旧配置的在途评估
        resetBreachState(id);
        store.update(id, existing);
        // 规则定义变化（指标 / 阈值 / 持续条件）后再次重置边沿状态并递增代次：
        // 否则旧的 firing=true 会让新条件永远不再触发，或「失效与落库之间」启动的旧配置评估回填边沿状态。
        resetBreachState(id);
        return AlertRuleView.of(existing);
    }

    public void delete(Long id) {
        if (store.findById(id) == null) {
            throw BusinessException.badRequest("告警规则不存在: " + id);
        }
        resetBreachState(id);
        store.delete(id);
        resetBreachState(id);
    }

    public AlertRuleView setEnabled(Long id, boolean enabled) {
        AlertRuleDO existing = store.findById(id);
        if (existing == null) {
            throw BusinessException.badRequest("告警规则不存在: " + id);
        }
        existing.setEnabled(enabled);
        // 禁用 / 重新启用都重置边沿状态：
        // 禁用期间指标仍在超阈时，重新启用后应重新走「连续次数 + 持续时长」的完整判定，
        // 而不是沿用禁用前的 firing 标记导致永久不再触发；落库前后各失效一次以覆盖在途评估窗口。
        resetBreachState(id);
        store.update(id, existing);
        resetBreachState(id);
        return AlertRuleView.of(existing);
    }

    /**
     * 递增配置代次并清除指定规则的边沿状态（与评估状态迁移共用同一把锁）。
     * 配置变更前后的两次调用共同封闭「DB 已变更但代次未递增」的在途评估窗口，
     * 且不把持久化 I/O 纳入锁内。
     */
    private void resetBreachState(Long id) {
        synchronized (stateLock) {
            stateEpoch++;
            breachState.remove(id);
        }
    }

    // ---------------- 评估引擎 ----------------

    /**
     * 单次评估所有启用规则，返回本次新触发的告警条数。
     *
     * @param now 评估时刻（注入便于单测；生产由调度器传入 {@code Instant.now()}）
     */
    public int evaluateTick(Instant now) {
        List<AlertRuleDO> rules = store.findEnabled();
        if (rules.isEmpty()) {
            synchronized (stateLock) {
                breachState.clear();
            }
            return 0;
        }
        long epoch;
        synchronized (stateLock) {
            epoch = stateEpoch;
        }
        Set<Long> activeIds = new HashSet<>();
        for (AlertRuleDO r : rules) {
            if (r.getId() != null) {
                activeIds.add(r.getId());
            }
        }
        // 清理已删除规则的边沿状态，避免长期运行内存无界增长
        synchronized (stateLock) {
            breachState.keySet().removeIf(id -> !activeIds.contains(id));
        }
        // 一轮评估只采样一次（CPU 快照含 200ms 睡眠，且错误日志计数为 DB 聚合）
        Map<AlertRuleRules.MetricKey, BigDecimal> samples = sampler.sampleAll();
        int fired = 0;
        for (AlertRuleDO rule : rules) {
            if (rule.getId() == null) {
                continue;
            }
            // 单条规则异常不得中断整轮评估：否则一条坏规则会让本轮其余规则全部跳过
            try {
                if (evaluateRule(rule, now, samples, epoch)) {
                    fired++;
                }
            } catch (Exception e) {
                log.warn("告警规则评估失败（已跳过本规则）ruleId={} name={}",
                        rule.getId(), rule.getRuleName(), e);
            }
        }
        return fired;
    }

    /** 评估单条规则；返回本次是否触发。 */
    private boolean evaluateRule(AlertRuleDO rule, Instant now,
                                 Map<AlertRuleRules.MetricKey, BigDecimal> samples, long epoch) {
        AlertRuleRules.MetricKey mk = AlertRuleRules.parseMetricKey(rule.getMetricKey());
        AlertRuleRules.Comparator cmp = AlertRuleRules.parseComparator(rule.getComparator());
        if (mk == null || cmp == null) {
            return false;
        }
        BigDecimal actual = samples.get(mk);
        boolean breached = AlertRuleRules.compare(actual, cmp, rule.getThreshold());
        int need = rule.getConsecutiveCount() == null ? 1 : rule.getConsecutiveCount();
        int forDur = rule.getForDurationSec() == null ? 0 : rule.getForDurationSec();

        // 不可变状态 + 代次锁：采样期间规则被更新/删除时丢弃旧配置的评估结果，
        // 不得再 putIfAbsent 重建已被 resetBreachState 移除的边沿状态
        Decision[] outcome = new Decision[1];
        BreachState[] state = new BreachState[1];
        synchronized (stateLock) {
            if (epoch != stateEpoch) {
                return false;
            }
            breachState.compute(rule.getId(), (k, prev) -> {
                outcome[0] = transition(prev == null ? BreachState.INITIAL : prev, breached, now, need, forDur);
                state[0] = outcome[0].state();
                return state[0];
            });
        }
        if (!outcome[0].fire()) {
            return false;
        }
        // 投递前按持久化配置复核：stateEpoch 只能覆盖本进程的配置变更窗口，
        // 若采样期间规则已落库禁用 / 改阈值 / 删除，持有旧快照的在途评估不得再发告警。
        AlertRuleDO current = store.findById(rule.getId());
        if (current == null || !Boolean.TRUE.equals(current.getEnabled())
                || !sameEffectiveConfig(rule, current)) {
            synchronized (stateLock) {
                if (epoch == stateEpoch) {
                    breachState.remove(rule.getId());
                }
            }
            log.info("丢弃配置已变更的在途告警评估 ruleId={}", rule.getId());
            return false;
        }
        // 以「规则 + 本轮越限起点」派生确定性 ID：投递失败回退边沿后下轮重试沿用同一 ID，
        // 收件箱与事件流不会为同一次告警重复入库；恢复后再次越限起点变化则生成新条目
        String episodeId = java.util.UUID.nameUUIDFromBytes(
                (rule.getId() + ":" + state[0].firstBreachAt()).getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .toString();
        AlertInboxEntry entry = AlertRuleRules.buildEntry(rule, actual, now, episodeId);
        try {
            receiver.ingestSynthetic(entry);
            dispatcher.dispatch(rule, entry, actual);
        } catch (Exception e) {
            // 投递失败时回退 firing 边沿（保留连续越限计数），使下个采样周期可重试，
            // 避免「已置 firing 但告警从未送达」导致持续越限期间永久丢失。
            synchronized (stateLock) {
                if (epoch == stateEpoch) {
                    breachState.computeIfPresent(rule.getId(), (k, s) ->
                            new BreachState(false, s.consecutive(), s.firstBreachAt()));
                }
            }
            log.warn("告警投递失败（已回退触发边沿待下轮重试）ruleId={}", rule.getId(), e);
            return false;
        }
        log.info("告警规则触发 name={} metric={} actual={} threshold={}",
                rule.getRuleName(), mk, actual, rule.getThreshold());
        return true;
    }

    /** 比对会影响告警判定的有效配置项，防止旧规则快照在配置修改后继续投递。 */
    private static boolean sameEffectiveConfig(AlertRuleDO a, AlertRuleDO b) {
        return Objects.equals(a.getMetricKey(), b.getMetricKey())
                && Objects.equals(a.getComparator(), b.getComparator())
                && Objects.equals(a.getThreshold(), b.getThreshold())
                && Objects.equals(a.getSeverity(), b.getSeverity())
                && Objects.equals(a.getChannelType(), b.getChannelType())
                && Objects.equals(a.getConsecutiveCount(), b.getConsecutiveCount())
                && Objects.equals(a.getForDurationSec(), b.getForDurationSec());
    }

    private static Decision transition(BreachState prev, boolean breached, Instant now, int need, int forDur) {
        if (!breached) {
            return new Decision(BreachState.INITIAL, false);
        }
        int consecutive = prev.consecutive() + 1;
        Instant first = prev.firstBreachAt() == null ? now : prev.firstBreachAt();
        long durSec = Duration.between(first, now).getSeconds();
        boolean fire = consecutive >= need && (forDur <= 0 || durSec >= forDur) && !prev.firing();
        return new Decision(new BreachState(fire || prev.firing(), consecutive, first), fire);
    }

    // ---------------- 映射 ----------------

    private AlertRuleDO toDO(AlertRuleCreateRequest req) {
        AlertRuleDO d = new AlertRuleDO();
        d.setRuleName(req.ruleName());
        d.setMetricKey(req.metricKey());
        d.setComparator(req.comparator());
        d.setThreshold(req.threshold());
        d.setSeverity(req.severity());
        d.setForDurationSec(req.forDurationSec() == null ? 0 : req.forDurationSec());
        d.setConsecutiveCount(req.consecutiveCount() == null ? 1 : req.consecutiveCount());
        d.setChannelType(req.channelType());
        d.setChannelConfig(req.channelConfig());
        d.setEnabled(req.enabled() == null ? Boolean.FALSE : req.enabled());
        d.setRemark(req.remark());
        return d;
    }

    private void apply(AlertRuleDO d, AlertRuleUpdateRequest req) {
        if (req.ruleName() != null) {
            d.setRuleName(req.ruleName());
        }
        if (req.metricKey() != null) {
            d.setMetricKey(req.metricKey());
        }
        if (req.comparator() != null) {
            d.setComparator(req.comparator());
        }
        if (req.threshold() != null) {
            d.setThreshold(req.threshold());
        }
        if (req.severity() != null) {
            d.setSeverity(req.severity());
        }
        if (req.forDurationSec() != null) {
            d.setForDurationSec(req.forDurationSec());
        }
        if (req.consecutiveCount() != null) {
            d.setConsecutiveCount(req.consecutiveCount());
        }
        if (req.channelType() != null) {
            d.setChannelType(req.channelType());
        }
        if (req.channelConfig() != null) {
            d.setChannelConfig(req.channelConfig());
        }
        if (req.enabled() != null) {
            d.setEnabled(req.enabled());
        }
        if (req.remark() != null) {
            d.setRemark(req.remark());
        }
    }

    /** 单条规则的不可变边沿触发状态（进程内，由 compute 原子替换）。 */
    private record BreachState(boolean firing, int consecutive, Instant firstBreachAt) {
        static final BreachState INITIAL = new BreachState(false, 0, null);
    }

    /** 状态迁移结果：新的边沿状态 + 本轮是否新触发。 */
    private record Decision(BreachState state, boolean fire) {
    }
}
