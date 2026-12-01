package com.acme.scaffold.kafka.monitor.domain;

/**
 * 死信（毒消息）批量补偿结果。
 *
 * @param requested 去重后的请求数
 * @param succeeded 实际成功数（不存在的 ID 静默跳过——批量幂等，不做「部分失败即整批回滚」）
 */
public record KafkaPoisonBatchResultView(
        int requested,
        int succeeded
) {
}
