package com.acme.scaffold.monitor.alert.service;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.monitor.alert.AlertInboxEntry;
import com.acme.scaffold.monitor.alert.AlertProperties;
import com.acme.scaffold.monitor.alert.AlertReceiverService;
import com.acme.scaffold.monitor.alert.rules.AlertRuleRules;
import com.acme.scaffold.monitor.alert.rules.AlertWebhookTargetRules;
import com.acme.scaffold.monitor.domain.AlertRuleCreateRequest;
import com.acme.scaffold.monitor.domain.AlertRulePreviewView;
import com.acme.scaffold.monitor.domain.AlertRuleUpdateRequest;
import com.acme.scaffold.monitor.domain.AlertRuleView;
import com.acme.scaffold.monitor.entity.AlertRule;
import java.math.BigDecimal;
import java.time.Duration;

import java.time.Instant;
import java.util.List;
import java.util.Map;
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
    private final boolean allowPrivateWebhookTarget;

    /** 规则触发状态（进程内，重启丢失；仅用于边沿触发去重，不影响规则持久化）。 */
    private final Map<Long, BreachState> breachState = new ConcurrentHashMap<>();

    public AlertRuleService(AlertRuleStore store, MetricSampler sampler,
                            AlertReceiverService receiver, AlertDispatchService dispatcher,
                            AlertProperties properties) {
        this.store = store;
        this.sampler = sampler;
        this.receiver = receiver;
        this.dispatcher = dispatcher;
        this.allowPrivateWebhookTarget = properties.getWebhook().isAllowPrivateNetwork();
    }

    /**
     * WEBHOOK 渠道地址保存时校验（SSRF 防护第一道门）：scheme 白名单 + 内网/保留地址拦截，
     * 与出站链路（{@link AlertDispatchService}）共用 {@link AlertWebhookTargetRules}；
     * 不通过以 400 返回，错误不落库。
     */
    private void validateWebhookTarget(AlertRule rule) {
        if (AlertRuleRules.ChannelType.WEBHOOK != AlertRuleRules.parseChannelType(rule.getChannelType())) {
            return;
        }
        String url = rule.getChannelConfig();
        if (url == null || url.isBlank()) {
            return; // 渠道配置非空校验由 AlertRuleRules.validate 负责
        }
        List<String> errors = AlertWebhookTargetRules.validate(url, allowPrivateWebhookTarget);
        if (!errors.isEmpty()) {
            throw BusinessException.badRequest(String.join("; ", errors));
        }
    }

    // ---------------- CRUD ----------------

    public List<AlertRuleView> list() {
        return store.findAll().stream().map(AlertRuleView::of).toList();
    }

    public AlertRuleView get(Long id) {
        AlertRule d = store.findById(id);
        if (d == null) {
            throw BusinessException.badRequest("告警规则不存在: " + id);
        }
        return AlertRuleView.of(d);
    }

    public AlertRuleView create(AlertRuleCreateRequest req) {
        AlertRule d = toDO(req);
        List<String> errs = AlertRuleRules.validate(d);
        if (!errs.isEmpty()) {
            throw BusinessException.badRequest(String.join("; ", errs));
        }
        validateWebhookTarget(d);
        store.insert(d);
        return AlertRuleView.of(d);
    }

    public AlertRuleView update(Long id, AlertRuleUpdateRequest req) {
        AlertRule existing = store.findById(id);
        if (existing == null) {
            throw BusinessException.badRequest("告警规则不存在: " + id);
        }
        apply(existing, req);
        List<String> errs = AlertRuleRules.validate(existing);
        if (!errs.isEmpty()) {
            throw BusinessException.badRequest(String.join("; ", errs));
        }
        validateWebhookTarget(existing);
        store.update(id, existing);
        // 评估语义相关字段（指标/比较符/阈值/持续时长/连续次数）变更时重置触发状态：
        // 旧口径下累计的 consecutive / firstBreachAt / firing 对新阈值无意义，沿用会误触发或漏报
        if (req.metricKey() != null || req.comparator() != null || req.threshold() != null
                || req.forDurationSec() != null || req.consecutiveCount() != null) {
            breachState.remove(id);
        }
        return AlertRuleView.of(existing);
    }

    public void delete(Long id) {
        if (store.findById(id) == null) {
            throw BusinessException.badRequest("告警规则不存在: " + id);
        }
        store.delete(id);
        breachState.remove(id);
    }

    public AlertRuleView setEnabled(Long id, boolean enabled) {
        AlertRule existing = store.findById(id);
        if (existing == null) {
            throw BusinessException.badRequest("告警规则不存在: " + id);
        }
        existing.setEnabled(enabled);
        store.update(id, existing);
        if (!enabled) {
            // 禁用即失忆：禁用期间不参与评估，残留的 firing / consecutive / firstBreachAt 已过期，
            // 重新启用后按全新窗口计数；同时防止禁用规则的状态条目在映射中长期残留
            breachState.remove(id);
        }
        return AlertRuleView.of(existing);
    }

    /**
     * 当前进程内留存触发状态的规则数（可观测口径）。
     * 正常应 ≤ 已启用规则数；禁用/删除/配置变更都会即时清理对应条目。
     */
    public int trackedStateCount() {
        return breachState.size();
    }

    // ---------------- 评估引擎 ----------------

    /**
     * 单次评估所有启用规则，返回本次新触发的告警条数。
     *
     * @param now 评估时刻（注入便于单测；生产由调度器传入 {@code Instant.now()}）
     */
    public int evaluateTick(Instant now) {
        int fired = 0;
        for (AlertRule rule : store.findEnabled()) {
            if (rule.getId() == null) {
                continue;
            }
            AlertRuleRules.MetricKey mk = AlertRuleRules.parseMetricKey(rule.getMetricKey());
            AlertRuleRules.Comparator cmp = AlertRuleRules.parseComparator(rule.getComparator());
            if (mk == null || cmp == null) {
                continue;
            }
            BigDecimal actual = sampler.sample(mk);
            boolean breached = AlertRuleRules.compare(actual, cmp, rule.getThreshold());
            BreachState st = breachState.computeIfAbsent(rule.getId(), k -> new BreachState());
            if (!breached) {
                st.firing = false;
                st.consecutive = 0;
                st.firstBreachAt = null;
                continue;
            }
            st.consecutive++;
            if (st.firstBreachAt == null) {
                st.firstBreachAt = now;
            }
            int need = rule.getConsecutiveCount() == null ? 1 : rule.getConsecutiveCount();
            boolean sustained = st.consecutive >= need;
            long durSec = Duration.between(st.firstBreachAt, now).getSeconds();
            int forDur = rule.getForDurationSec() == null ? 0 : rule.getForDurationSec();
            boolean durOk = forDur <= 0 || durSec >= forDur;
            if (sustained && durOk && !st.firing) {
                AlertInboxEntry entry = AlertRuleRules.buildEntry(rule, actual, now);
                receiver.ingestSynthetic(entry);
                dispatcher.dispatch(rule, entry, actual);
                st.firing = true;
                fired++;
                log.info("告警规则触发 name={} metric={} actual={} threshold={}",
                        rule.getRuleName(), mk, actual, rule.getThreshold());
            }
        }
        return fired;
    }

    /**
     * 单条规则试运行（dry-run）：即时采样指标并按规则配置判定，返回预览结果。
     *
     * <p><b>只读</b>：不修改 {@link #breachState}、不入收件箱、不出站 Webhook——
     * 供运维在保存配置后验证阈值/比较符/持续与连续门槛是否按预期工作。
     * {@code wouldFireNow} 预测口径：若此刻是真实评估周期且仍超阈是否会触发，
     * 即 {@code breached && (当前连续+1) >= 连续门槛 && 持续时长达成 && 未处于 firing}；
     * 无状态（新规则/禁用过/刚改配置）且配置了持续时长时，持续时长视为从本次起算、
     * 尚未达成（与评估引擎首超记账一致）。</p>
     *
     * @param id  规则 ID（不存在抛 400）
     * @param now 试运行时刻（注入便于单测；生产传 {@code Instant.now()}）
     */
    public AlertRulePreviewView previewEvaluate(Long id, Instant now) {
        AlertRule rule = store.findById(id);
        if (rule == null) {
            throw BusinessException.badRequest("告警规则不存在: " + id);
        }
        AlertRuleRules.MetricKey mk = AlertRuleRules.parseMetricKey(rule.getMetricKey());
        AlertRuleRules.Comparator cmp = AlertRuleRules.parseComparator(rule.getComparator());
        int forDur = rule.getForDurationSec() == null ? 0 : rule.getForDurationSec();
        int need = rule.getConsecutiveCount() == null ? 1 : rule.getConsecutiveCount();

        if (mk == null || cmp == null) {
            return new AlertRulePreviewView(String.valueOf(rule.getId()), rule.getRuleName(),
                    rule.getMetricKey(), rule.getComparator(), rule.getThreshold(), null,
                    false, forDur, need, 0, false, false,
                    "指标类型或比较符非法（规则配置错误），评估引擎会跳过该规则");
        }
        BigDecimal actual = sampler.sample(mk);
        if (actual == null) {
            return new AlertRulePreviewView(String.valueOf(rule.getId()), rule.getRuleName(),
                    rule.getMetricKey(), rule.getComparator(), rule.getThreshold(), null,
                    false, forDur, need, 0, false, false,
                    "指标当前不可用（采集失败或容器不支持），无法判定");
        }
        boolean breached = AlertRuleRules.compare(actual, cmp, rule.getThreshold());
        BreachState st = breachState.get(id);
        int currentConsecutive = st == null ? 0 : st.consecutive;
        boolean currentlyFiring = st != null && st.firing;
        // 持续时长：有状态沿用首超时间，无状态从本次起算（本次时长为 0）
        long durSec = st == null || st.firstBreachAt == null
                ? 0L : Duration.between(st.firstBreachAt, now).getSeconds();
        boolean durOk = forDur <= 0 || durSec >= forDur;
        boolean wouldFireNow = breached && (currentConsecutive + 1) >= need && durOk && !currentlyFiring;
        String note = null;
        if (breached && !durOk) {
            note = st == null
                    ? "已超阈但持续时长（" + forDur + "s）尚未达成：新窗口从本次起算"
                    : "已超阈但持续时长（" + forDur + "s）尚未达成：已持续 " + durSec + "s";
        } else if (breached && !wouldFireNow && currentlyFiring) {
            note = "已处于 firing 状态：持续超阈期间不会重复触发，恢复后再次超阈才会重新告警";
        }
        return new AlertRulePreviewView(String.valueOf(rule.getId()), rule.getRuleName(),
                rule.getMetricKey(), rule.getComparator(), rule.getThreshold(), actual,
                breached, forDur, need, currentConsecutive, currentlyFiring, wouldFireNow, note);
    }

    // ---------------- 映射 ----------------

    private AlertRule toDO(AlertRuleCreateRequest req) {
        AlertRule d = new AlertRule();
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

    private void apply(AlertRule d, AlertRuleUpdateRequest req) {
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

    /** 单条规则的边沿触发状态（进程内）。 */
    private static final class BreachState {
        boolean firing = false;
        int consecutive = 0;
        Instant firstBreachAt = null;
    }
}
