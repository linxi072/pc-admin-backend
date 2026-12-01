package com.acme.scaffold.kafka.consumer.domain.model;

import java.time.LocalDateTime;
import lombok.Data;

/**
 * 毒消息（死信）持久化实体（对应 {@code sys_kafka_poison}，DDL 见 db/init/ddl.sql）。
 *
 * <p>承载 {@link PoisonMessage} 的九个业务字段落库。主键 {@code id} 为雪花 ID
 * （由 SqlWriters 自动填充），毒消息自身的 UUID 稳定标识独立存于 {@code poison_id} 列
 * （唯一索引兜底幂等，补偿接口按此列定位）。无 tenant_id / deleted / version 列：
 * 死信为平台级运维留痕（消费容器运行于无 TenantContext 的后台线程），补偿即物理删行。</p>
 */
@Data
public class SysKafkaPoison {

    /** 主键（雪花 ID，SqlWriters 自动填充）。 */
    private Long id;

    /** 毒消息稳定标识（UUID），REST 补偿路径按此定位。 */
    private String poisonId;

    /** Kafka 主题。 */
    private String topic;

    /** 分区号。 */
    private Integer partition;

    /** 分区内位次。 */
    private Long offset;

    /** message key（业务唯一键；Kafka 允许为 null，此时不入库）。 */
    private String msgKey;

    /** 负载预览（截断至 200 字符，避免大报文撑爆列宽与堆内存）。 */
    private String payloadPreview;

    /** 失败次数（达到上限 MAX_DELIVERY_ATTEMPTS）。 */
    private Integer attempts;

    /** 末次失败异常信息（仅类名+消息，敏感细节不入库）。 */
    private String lastError;

    /** 判定为毒消息的时间戳（毫秒，与 PoisonMessage.detectedAtEpochMillis 同口径）。 */
    private Long detectedAt;

    /** 落库时间（SqlWriters 自动填充）。 */
    private LocalDateTime createdAt;

    /** 更新时间（SqlWriters 自动填充；行不可变，实际等于 createdAt）。 */
    private LocalDateTime updatedAt;
}
