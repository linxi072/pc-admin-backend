package com.acme.scaffold.kafka.consumer.service;

import com.acme.scaffold.kafka.consumer.domain.model.PoisonMessage;
import java.util.List;

/**
 * 毒消息（死信）存储端口。
 *
 * <p>进程内实现（{@link InMemoryPoisonMessageStore}）保持历史「重启清零」语义；
 * DSL 实现（{@link DslPoisonMessageStore}）落库 {@code sys_kafka_poison} 表，
 * 容器重启后死信仍可查看/补偿。消费容器只依赖本端口，不感知存储介质。</p>
 *
 * <p>线程约定：消费容器单线程写入；REST 补偿/查询并发访问——实现须保证遍历安全。</p>
 */
public interface PoisonMessageStore {

    /**
     * 保存毒消息（id 为 UUID，实现无需处理冲突）。
     *
     * @return 是否成功入存（存储不可用时返回 false，调用方仅计数+日志兜底）
     */
    boolean save(PoisonMessage poison);

    /**
     * 按 id 移除毒消息。
     *
     * @return 被移除的毒消息（消费侧需其位点/key 元数据清除失败计数与版本表占位）；不存在返回 null
     */
    PoisonMessage remove(String id);

    /** 全量快照（实现须返回副本，遍历安全）。 */
    List<PoisonMessage> findAll();

    /** 当前条目数（用于消费侧容量封顶判断）。 */
    int size();
}
