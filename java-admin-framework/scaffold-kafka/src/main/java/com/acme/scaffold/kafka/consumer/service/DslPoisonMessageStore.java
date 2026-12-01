package com.acme.scaffold.kafka.consumer.service;

import com.acme.scaffold.kafka.consumer.domain.model.PoisonMessage;
import com.acme.scaffold.kafka.consumer.domain.model.SysKafkaPoison;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;

/**
 * 毒消息（死信）落库存储：{@code sys_kafka_poison} 表承载，容器重启后死信仍可查看/补偿。
 *
 * <p>容错约定（与端口契约一致）：数据库不可用属「存储降级」而非「消费失败」——
 * 全部读写异常被捕获并降级（save 返回 false 由消费侧计数+ERROR 日志兜底；
 * remove 返回 null 视为不存在，补偿天然幂等；findAll 返回空快照；size 返回 0），
 * 绝不向消费主循环上抛异常，避免存储故障放大为消息积压。
 * 死信为平台级留痕（消费容器运行于无 TenantContext 的后台线程），表无 tenant_id 列。</p>
 */
@Slf4j
public class DslPoisonMessageStore implements PoisonMessageStore {

    private static final SqlTables.TableRef TABLE = SqlTables.SYS_KAFKA_POISON;

    private final DSLContext dsl;

    public DslPoisonMessageStore(DSLContext dsl) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
    }

    @Override
    public boolean save(PoisonMessage poison) {
        try {
            SqlWriters.insert(dsl, TABLE, toRow(poison));
            return true;
        } catch (RuntimeException ex) {
            log.warn("毒消息落库失败（仅计数与日志兜底，可经 /api/kafka/consumer/poison 观测）: "
                    + "poisonId={}, 异常={}", poison.id(), ex.toString());
            return false;
        }
    }

    @Override
    public PoisonMessage remove(String poisonId) {
        try {
            SysKafkaPoison row = SqlWriters.fetchOne(dsl, TABLE, SysKafkaPoison.class,
                    TABLE.field("poison_id", String.class).eq(poisonId));
            if (row == null) {
                return null;
            }
            SqlWriters.deleteByColumn(dsl, TABLE, "poison_id", poisonId);
            return toMessage(row);
        } catch (RuntimeException ex) {
            log.warn("毒消息移除失败（视为不存在，补偿可重试）: poisonId={}, 异常={}",
                    poisonId, ex.toString());
            return null;
        }
    }

    @Override
    public List<PoisonMessage> findAll() {
        try {
            return SqlWriters.fetchList(dsl, TABLE, SysKafkaPoison.class, DSL.trueCondition(),
                            TABLE.field("detected_at", Long.class).desc())
                    .stream().map(this::toMessage).toList();
        } catch (RuntimeException ex) {
            log.warn("毒消息列表查询失败（返回空快照）: 异常={}", ex.toString());
            return List.of();
        }
    }

    @Override
    public int size() {
        try {
            long total = SqlWriters.count(dsl, TABLE, DSL.trueCondition());
            return (int) Math.min(total, Integer.MAX_VALUE);
        } catch (RuntimeException ex) {
            log.warn("毒消息计数失败（按 0 处理，写入侧由 save 失败兜底）: 异常={}", ex.toString());
            return 0;
        }
    }

    // ---- 领域模型 ↔ 落库实体映射 ----

    private static SysKafkaPoison toRow(PoisonMessage p) {
        SysKafkaPoison row = new SysKafkaPoison();
        row.setPoisonId(p.id());
        row.setTopic(p.topic());
        row.setPartition(p.partition());
        row.setOffset(p.offset());
        row.setMsgKey(p.key());
        row.setPayloadPreview(p.payloadPreview());
        row.setAttempts(p.attempts());
        row.setLastError(truncate(p.lastError()));
        row.setDetectedAt(p.detectedAtEpochMillis());
        return row;
    }

    /** 列宽守卫：超长异常信息截断（避免 insert 因数据超长失败而丢失死信留痕）。 */
    private static String truncate(String error) {
        if (error == null || error.length() <= 1000) {
            return error;
        }
        return error.substring(0, 1000) + "...(truncated)";
    }

    private PoisonMessage toMessage(SysKafkaPoison row) {
        return new PoisonMessage(row.getPoisonId(), row.getTopic(),
                row.getPartition() == null ? 0 : row.getPartition(),
                row.getOffset() == null ? 0L : row.getOffset(),
                row.getMsgKey(), row.getPayloadPreview(),
                row.getAttempts() == null ? 0 : row.getAttempts(),
                row.getLastError(),
                row.getDetectedAt() == null ? 0L : row.getDetectedAt());
    }
}
