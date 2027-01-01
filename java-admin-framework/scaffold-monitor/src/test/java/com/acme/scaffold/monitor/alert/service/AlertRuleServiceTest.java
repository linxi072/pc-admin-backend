package com.acme.scaffold.monitor.alert.service;

import com.acme.scaffold.monitor.alert.AlertInboxEntry;
import com.acme.scaffold.monitor.alert.AlertProperties;
import com.acme.scaffold.monitor.alert.AlertReceiverService;
import com.acme.scaffold.monitor.alert.rules.AlertRuleRules.MetricKey;
import com.acme.scaffold.monitor.entity.AlertRuleDO;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 告警评估引擎：单轮一次采样与边沿状态并发安全回归。 */
class AlertRuleServiceTest {

    @Test
    void samplesOncePerTickAndEdgeTriggers() {
        List<AlertRuleDO> rules = new ArrayList<>();
        for (long id = 1L; id <= 3L; id++) {
            rules.add(rule(id, "规则" + id));
        }
        FakeStore store = new FakeStore(rules);
        FakeSampler sampler = new FakeSampler(new BigDecimal("90"));
        AlertReceiverService receiver = new AlertReceiverService(new AlertProperties(), e -> { });
        AlertDispatchService dispatcher = new AlertDispatchService() {
            @Override public void dispatch(AlertRuleDO rule, AlertInboxEntry entry, BigDecimal actual) { }
        };
        AlertRuleService service = new AlertRuleService(store, sampler, receiver, dispatcher);

        Instant now = Instant.parse("2026-12-29T00:00:00Z");
        assertEquals(3, service.evaluateTick(now));
        assertEquals(1, sampler.calls, "一轮评估只应采样一次");
        assertEquals(3, receiver.inboxSize());

        assertEquals(0, service.evaluateTick(now.plusSeconds(60)));
        assertEquals(2, sampler.calls, "持续超阈不得重复触发");
        assertEquals(3, receiver.inboxSize());

        sampler.value = new BigDecimal("10");
        assertEquals(0, service.evaluateTick(now.plusSeconds(120)));
        sampler.value = new BigDecimal("95");
        assertEquals(3, service.evaluateTick(now.plusSeconds(180)));
        assertEquals(6, receiver.inboxSize(), "恢复后再次超阈应重新触发");

        store.rules.clear();
        assertEquals(0, service.evaluateTick(now.plusSeconds(240)));
        assertEquals(5, sampler.calls, "无启用规则时不应采样");
    }

    @Test
    void failedWebhookRetryDoesNotDuplicateInboxEntry() {
        AlertRuleDO rule = rule(1L, "规则1");
        FakeStore store = new FakeStore(new ArrayList<>(List.of(rule)));
        FakeSampler sampler = new FakeSampler(new BigDecimal("90"));
        AlertReceiverService receiver = new AlertReceiverService(new AlertProperties(), e -> { });
        int[] dispatchCalls = {0};
        AlertDispatchService dispatcher = new AlertDispatchService() {
            @Override public void dispatch(AlertRuleDO r, AlertInboxEntry entry, BigDecimal actual) {
                dispatchCalls[0]++;
                if (dispatchCalls[0] == 1) {
                    throw new IllegalStateException("webhook unavailable");
                }
            }
        };
        AlertRuleService service = new AlertRuleService(store, sampler, receiver, dispatcher);

        Instant now = Instant.parse("2026-12-29T00:00:00Z");
        assertEquals(0, service.evaluateTick(now), "首次投递失败应回退 firing 边沿待重试");
        assertEquals(1, receiver.inboxSize());
        assertEquals(1, service.evaluateTick(now.plusSeconds(60)), "下轮应重试投递");
        assertEquals(2, dispatchCalls[0]);
        assertEquals(1, receiver.inboxSize(), "同一越限周期重试不得重复入箱");

        sampler.value = new BigDecimal("10");
        assertEquals(0, service.evaluateTick(now.plusSeconds(120)));
        sampler.value = new BigDecimal("95");
        assertEquals(1, service.evaluateTick(now.plusSeconds(180)));
        assertEquals(2, receiver.inboxSize(), "恢复后再次越限应产生新告警条目");
    }

    @Test
    void configMutationInvalidatesInFlightEvaluationWithStaleRules() throws Exception {
        FakeStore store = new FakeStore(new ArrayList<>(List.of(rule(1L, "规则1"))));
        FakeSampler sampler = new FakeSampler(new BigDecimal("90"));
        AlertReceiverService receiver = new AlertReceiverService(new AlertProperties(), e -> { });
        AlertDispatchService dispatcher = new AlertDispatchService() {
            @Override public void dispatch(AlertRuleDO r, AlertInboxEntry entry, BigDecimal actual) { }
        };
        AlertRuleService service = new AlertRuleService(store, sampler, receiver, dispatcher);

        Instant now = Instant.parse("2026-12-29T00:00:00Z");
        assertEquals(1, service.evaluateTick(now));
        assertEquals(1, receiver.inboxSize());

        // 模拟在途评估：配置已落库（禁用），但评估线程持有的仍是变更前的规则快照
        store.onMutation = () -> {
            Thread inFlight = new Thread(() -> {
                store.staleEnabled = List.of(rule(1L, "规则1"));
                service.evaluateTick(now.plusSeconds(60));
                store.staleEnabled = null;
            }, "alert-rule-in-flight-evaluation");
            inFlight.start();
            try {
                inFlight.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        service.setEnabled(1L, false);
        assertEquals(1, receiver.inboxSize(), "配置变更后不得再用旧规则快照触发告警");
    }

    private static AlertRuleDO rule(long id, String name) {
        AlertRuleDO d = new AlertRuleDO();
        d.setId(id);
        d.setRuleName(name);
        d.setMetricKey("CPU_USAGE");
        d.setComparator("GT");
        d.setThreshold(new BigDecimal("80"));
        d.setSeverity("WARNING");
        d.setChannelType("INBOX");
        d.setConsecutiveCount(1);
        d.setForDurationSec(0);
        d.setEnabled(true);
        return d;
    }

    private static final class FakeStore implements AlertRuleStore {
        List<AlertRuleDO> rules;
        List<AlertRuleDO> staleEnabled;
        Runnable onMutation;

        FakeStore(List<AlertRuleDO> rules) {
            this.rules = rules;
        }

        @Override public List<AlertRuleDO> findAll() { return List.copyOf(rules); }
        @Override public List<AlertRuleDO> findEnabled() {
            return List.copyOf(staleEnabled != null ? staleEnabled : rules);
        }
        @Override public AlertRuleDO findById(Long id) {
            return rules.stream().filter(r -> id.equals(r.getId())).findFirst().orElse(null);
        }
        @Override public void insert(AlertRuleDO rule) { rules.add(rule); }
        @Override public void update(Long id, AlertRuleDO rule) {
            for (int i = 0; i < rules.size(); i++) {
                if (id.equals(rules.get(i).getId())) {
                    rules.set(i, rule);
                    if (onMutation != null) {
                        onMutation.run();
                    }
                    return;
                }
            }
        }
        @Override public void delete(Long id) {
            rules.removeIf(r -> id.equals(r.getId()));
            if (onMutation != null) {
                onMutation.run();
            }
        }
    }

    private static final class FakeSampler extends MetricSampler {
        BigDecimal value;
        int calls;

        FakeSampler(BigDecimal value) {
            super(null, null, null, null);
            this.value = value;
        }

        @Override
        public Map<MetricKey, BigDecimal> sampleAll() {
            calls++;
            Map<MetricKey, BigDecimal> out = new EnumMap<>(MetricKey.class);
            for (MetricKey key : MetricKey.values()) {
                out.put(key, key == MetricKey.CPU_USAGE ? value : null);
            }
            return out;
        }
    }
}
