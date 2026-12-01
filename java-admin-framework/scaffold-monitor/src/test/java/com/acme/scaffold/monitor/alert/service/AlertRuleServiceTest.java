package com.acme.scaffold.monitor.alert.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.monitor.alert.AlertInboxEntry;
import com.acme.scaffold.monitor.alert.AlertProperties;
import com.acme.scaffold.monitor.alert.AlertReceiverService;
import com.acme.scaffold.monitor.domain.AlertRuleCreateRequest;
import com.acme.scaffold.monitor.domain.AlertRulePreviewView;
import com.acme.scaffold.monitor.domain.AlertRuleUpdateRequest;
import com.acme.scaffold.monitor.entity.AlertRule;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 告警规则评估引擎状态机单测：触发状态（BreachState）的生命周期必须与规则配置一致。
 *
 * <p>覆盖口径：
 * <ul>
 *   <li>删除规则 → 状态即时清理（既有行为）；</li>
 *   <li>禁用规则 → 状态即时清理（禁用即失忆，防条目残留 + 防过期 firing 复用）；</li>
 *   <li>更新评估语义字段（指标/比较符/阈值/持续时长/连续次数）→ 状态重置；</li>
 *   <li>更新非评估字段（如备注）→ 状态保留，连续计数不中断；</li>
 *   <li>边沿触发：持续超阈只触发一次，恢复后再次超阈可重新触发。</li>
 * </ul>
 */
class AlertRuleServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final long RULE_ID = 42L;

    private AlertRuleStore store;
    private MetricSampler sampler;
    private AlertReceiverService receiver;
    private AlertDispatchService dispatcher;
    private AlertRuleService service;

    @BeforeEach
    void setUp() {
        store = mock(AlertRuleStore.class);
        sampler = mock(MetricSampler.class);
        receiver = mock(AlertReceiverService.class);
        dispatcher = mock(AlertDispatchService.class);
        service = new AlertRuleService(store, sampler, receiver, dispatcher, new AlertProperties());
    }

    @Test
    void deleteShouldClearTrackedState() {
        rule(2);
        when(store.findEnabled()).thenReturn(List.of(rule(2)));
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(90));
        service.evaluateTick(NOW);
        assertEquals(1, service.trackedStateCount());

        when(store.findById(RULE_ID)).thenReturn(rule(2));
        service.delete(RULE_ID);

        assertEquals(0, service.trackedStateCount());
    }

    @Test
    void disableShouldClearTrackedStateAndForgetCounter() {
        when(store.findEnabled()).thenReturn(List.of(rule(2)));
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(90));
        // 第一次评估：连续 1/2，未触发，但状态已记账
        service.evaluateTick(NOW);
        assertEquals(1, service.trackedStateCount());

        when(store.findById(RULE_ID)).thenReturn(rule(2));
        service.setEnabled(RULE_ID, false);
        assertEquals(0, service.trackedStateCount());

        // 重新启用后按全新窗口计数：单次超阈不应立即触发
        when(store.findEnabled()).thenReturn(List.of(rule(2)));
        int fired = service.evaluateTick(NOW);
        assertEquals(0, fired);
        verify(receiver, never()).ingestSynthetic(any());
    }

    @Test
    void updateEvalFieldsShouldResetBreachState() {
        when(store.findEnabled()).thenReturn(List.of(rule(2)));
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(90));
        // 连续 1/2
        service.evaluateTick(NOW);
        assertEquals(1, service.trackedStateCount());

        // 修改阈值：旧口径的连续计数对新阈值无意义，必须重置
        when(store.findById(RULE_ID)).thenReturn(rule(2));
        service.update(RULE_ID, new AlertRuleUpdateRequest(
                null, null, null, BigDecimal.valueOf(70), null, null, null,
                null, null, null, null));

        assertEquals(0, service.trackedStateCount());
        // 重置后单次超阈不触发
        when(store.findEnabled()).thenReturn(List.of(rule(2)));
        int fired = service.evaluateTick(NOW);
        assertEquals(0, fired);
        verify(receiver, never()).ingestSynthetic(any());
    }

    @Test
    void updateNonEvalFieldsShouldKeepBreachState() {
        when(store.findEnabled()).thenReturn(List.of(rule(2)));
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(90));
        // 连续 1/2
        service.evaluateTick(NOW);

        // 仅改备注：评估语义未变，连续计数不中断
        when(store.findById(RULE_ID)).thenReturn(rule(2));
        service.update(RULE_ID, new AlertRuleUpdateRequest(
                null, null, null, null, null, null, null,
                null, null, null, "只改备注"));

        assertEquals(1, service.trackedStateCount());
        // 第二次超阈：连续 2/2，应触发
        int fired = service.evaluateTick(NOW);
        assertEquals(1, fired);
        verify(receiver).ingestSynthetic(any());
    }

    @Test
    void edgeTriggerShouldFireOnceUntilRecovery() {
        when(store.findEnabled()).thenReturn(List.of(rule(1)));
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(90));

        assertEquals(1, service.evaluateTick(NOW));
        // 持续超阈：不重复触发
        assertEquals(0, service.evaluateTick(NOW));
        assertEquals(0, service.evaluateTick(NOW));
        verify(receiver, never()).clearInbox();

        // 恢复正常：解除 firing
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(10));
        assertEquals(0, service.evaluateTick(NOW));

        // 再次超阈：重新触发
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(90));
        assertEquals(1, service.evaluateTick(NOW));
    }

    @Test
    void disabledRuleSetShouldNotBeEvaluated() {
        when(store.findEnabled()).thenReturn(List.of());
        int fired = service.evaluateTick(NOW);
        assertEquals(0, fired);
        assertEquals(0, service.trackedStateCount());
        verify(receiver, never()).ingestSynthetic(any());
    }

    // ---------------- 试运行（dry-run 预览） ----------------

    @Test
    void previewShouldNotMutateStateOrFire() {
        when(store.findById(RULE_ID)).thenReturn(rule(1));
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(90));

        AlertRulePreviewView v = service.previewEvaluate(RULE_ID, NOW);

        assertEquals(true, v.breached());
        assertEquals(0, v.currentConsecutive());
        assertEquals(true, v.wouldFireNow());
        assertEquals(0, service.trackedStateCount());
        verify(receiver, never()).ingestSynthetic(any());
        verify(dispatcher, never()).dispatch(any(), any(), any());
    }

    @Test
    void previewShouldReflectAccumulatedState() {
        when(store.findEnabled()).thenReturn(List.of(rule(2)));
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(90));
        service.evaluateTick(NOW);
        when(store.findById(RULE_ID)).thenReturn(rule(2));

        AlertRulePreviewView v = service.previewEvaluate(RULE_ID, NOW);

        assertEquals(1, v.currentConsecutive());
        assertEquals(false, v.currentlyFiring());
        // 若此刻是真实评估周期且仍超阈：连续 1+1 >= 2，应触发
        assertEquals(true, v.wouldFireNow());
        assertEquals(1, service.trackedStateCount());
    }

    @Test
    void previewShouldReportFiringAsAlreadyActive() {
        when(store.findEnabled()).thenReturn(List.of(rule(1)));
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(90));
        service.evaluateTick(NOW);
        when(store.findById(RULE_ID)).thenReturn(rule(1));

        AlertRulePreviewView v = service.previewEvaluate(RULE_ID, NOW);

        assertEquals(true, v.currentlyFiring());
        assertEquals(false, v.wouldFireNow());
        org.junit.jupiter.api.Assertions.assertNotNull(v.note());
    }

    @Test
    void previewShouldReportDurationNotMetForNewWindow() {
        when(store.findById(RULE_ID)).thenReturn(rule(1, 300));
        when(sampler.sample(any())).thenReturn(BigDecimal.valueOf(90));

        AlertRulePreviewView v = service.previewEvaluate(RULE_ID, NOW);

        assertEquals(true, v.breached());
        assertEquals(false, v.wouldFireNow());
        org.junit.jupiter.api.Assertions.assertTrue(v.note().contains("持续时长"));
        assertEquals(0, service.trackedStateCount());
    }

    @Test
    void previewShouldReportUnavailableMetric() {
        when(store.findById(RULE_ID)).thenReturn(rule(1));
        when(sampler.sample(any())).thenReturn(null);

        AlertRulePreviewView v = service.previewEvaluate(RULE_ID, NOW);

        assertEquals(false, v.breached());
        assertEquals(false, v.wouldFireNow());
        org.junit.jupiter.api.Assertions.assertNull(v.actualValue());
        org.junit.jupiter.api.Assertions.assertTrue(v.note().contains("不可用"));
    }

    @Test
    void previewShouldReportIllegalConfig() {
        AlertRule bad = rule(1);
        bad.setMetricKey("NOT_A_METRIC");
        when(store.findById(RULE_ID)).thenReturn(bad);

        AlertRulePreviewView v = service.previewEvaluate(RULE_ID, NOW);

        assertEquals(false, v.breached());
        assertEquals(false, v.wouldFireNow());
        org.junit.jupiter.api.Assertions.assertTrue(v.note().contains("非法"));
        verify(sampler, never()).sample(any());
    }

    @Test
    void previewMissingRuleShouldFail() {
        when(store.findById(RULE_ID)).thenReturn(null);
        org.junit.jupiter.api.Assertions.assertThrows(
                com.acme.scaffold.common.exception.BusinessException.class,
                () -> service.previewEvaluate(RULE_ID, NOW));
    }

    // ---------------- WEBHOOK 出站目标 SSRF 校验（保存时第一道门） ----------------

    @Test
    void createWebhookToLoopbackShouldFail() {
        AlertRuleCreateRequest req = new AlertRuleCreateRequest(
                "内网探测", "CPU_USAGE", "GT", BigDecimal.valueOf(50), "WARNING",
                0, 1, "WEBHOOK", "http://127.0.0.1:9090/hook", true, null);
        org.junit.jupiter.api.Assertions.assertThrows(
                com.acme.scaffold.common.exception.BusinessException.class,
                () -> service.create(req));
        verify(store, never()).insert(any());
    }

    @Test
    void createWebhookToPublicIpShouldPass() {
        // 203.0.113.0/24 为文档保留段（非内网段），字面 IP 不触发 DNS
        AlertRuleCreateRequest req = new AlertRuleCreateRequest(
                "外网回调", "CPU_USAGE", "GT", BigDecimal.valueOf(50), "WARNING",
                0, 1, "WEBHOOK", "http://203.0.113.10/hook", true, null);
        service.create(req);
        verify(store).insert(any());
    }

    private static AlertRule rule(int consecutiveCount) {
        return rule(consecutiveCount, 0);
    }

    private static AlertRule rule(int consecutiveCount, int forDurationSec) {
        AlertRule r = new AlertRule();
        r.setId(RULE_ID);
        r.setRuleName("cpu-超阈");
        r.setMetricKey("CPU_USAGE");
        r.setComparator("GT");
        r.setThreshold(BigDecimal.valueOf(50));
        r.setSeverity("WARNING");
        r.setChannelType("INBOX");
        r.setForDurationSec(forDurationSec);
        r.setConsecutiveCount(consecutiveCount);
        r.setEnabled(true);
        return r;
    }
}
