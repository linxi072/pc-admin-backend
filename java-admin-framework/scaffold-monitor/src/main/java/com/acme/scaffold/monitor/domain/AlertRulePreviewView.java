package com.acme.scaffold.monitor.domain;

import java.math.BigDecimal;

/**
 * 告警规则试运行（dry-run）预览视图。
 *
 * <p>由 {@code AlertRuleService#previewEvaluate} 产出：对单条规则即时采样指标并按其
 * 配置判定，<b>不修改触发状态、不入收件箱、不出站 Webhook</b>——供运维在保存配置后
 * 验证「阈值/比较符/持续与连续门槛」是否按预期工作，避免真实告警误报或漏报。</p>
 *
 * @param ruleId             规则 ID（字符串，雪花 ID 精度安全）
 * @param ruleName           规则名称
 * @param metricKey          指标键（枚举名；非法时为原值并置 note）
 * @param comparator         比较符（枚举名；非法时为原值并置 note）
 * @param threshold          阈值
 * @param actualValue        本次采样值（不可用时为 null 并置 note）
 * @param breached           本次采样是否超阈
 * @param forDurationSec     持续时长配置（秒）
 * @param consecutiveCount   连续次数配置
 * @param currentConsecutive 当前进程内已累计的连续超阈次数（重启/禁用/配置变更后为 0）
 * @param currentlyFiring    当前是否处于 firing 状态
 * @param wouldFireNow       若此刻是真实评估周期且仍超阈，是否会触发
 *                        （breached && 连续门槛达成 && 持续时长达成 && 未处于 firing）
 * @param note               附加说明（指标不可用 / 配置非法 / 持续时长尚在累计等；正常为 null）
 */
public record AlertRulePreviewView(String ruleId, String ruleName, String metricKey, String comparator,
                                   BigDecimal threshold, BigDecimal actualValue, boolean breached,
                                   int forDurationSec, int consecutiveCount,
                                   int currentConsecutive, boolean currentlyFiring,
                                   boolean wouldFireNow, String note) {
}
