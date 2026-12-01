package com.acme.scaffold.kafka.monitor.domain;

import java.util.List;
import lombok.Data;

/**
 * 死信（毒消息）批量补偿请求。
 *
 * <p>按显式 ID 列表操作（不做「一键全部」——批量丢弃误操作面大，须由前端勾选明确意图）。
 * 校验在 {@code KafkaMonitorService} 内显式执行：非空、无空白项、去重后上限 200 条/次。</p>
 */
@Data
public class KafkaPoisonBatchRequest {

    /** 毒消息 ID 列表（UUID，重复项自动去重）。 */
    private List<String> ids;
}
