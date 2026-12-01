package com.acme.scaffold.kafka.consumer.service;

import com.acme.scaffold.kafka.consumer.domain.model.PoisonMessage;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内毒消息（死信）存储：{@link ConcurrentHashMap} 承载，重启清零。
 *
 * <p>历史语义载体——从 {@code OrderedKafkaConsumer} 内嵌 {@code poisonStore} 表提取而来，
 * 行为与重构前逐字段一致：{@code findAll()} 返回副本（遍历安全），
 * {@code size()} 为 O(1) 表大小（消费侧容量封顶判断沿用）。
 * 持久化诉求由 {@link DslPoisonMessageStore} 承接，本实现保留用于：
 * 未装配数据源的门禁关闭环境、以及测试假实现兜底。</p>
 */
public class InMemoryPoisonMessageStore implements PoisonMessageStore {

    private final Map<String, PoisonMessage> entries = new ConcurrentHashMap<>();

    @Override
    public boolean save(PoisonMessage poison) {
        entries.put(poison.id(), poison);
        return true;
    }

    @Override
    public PoisonMessage remove(String id) {
        return entries.remove(id);
    }

    @Override
    public List<PoisonMessage> findAll() {
        return List.copyOf(entries.values());
    }

    @Override
    public int size() {
        return entries.size();
    }
}
