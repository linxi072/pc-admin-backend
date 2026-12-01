package com.acme.scaffold.kafka.consumer.config;

import com.acme.scaffold.kafka.consumer.adapter.KafkaRecordSource;
import com.acme.scaffold.kafka.consumer.service.DslPoisonMessageStore;
import com.acme.scaffold.kafka.consumer.service.InMemoryPoisonMessageStore;
import com.acme.scaffold.kafka.consumer.service.OrderedKafkaConsumer;
import com.acme.scaffold.kafka.consumer.service.OrderedRecordHandler;
import com.acme.scaffold.kafka.consumer.service.PoisonMessageStore;
import com.acme.scaffold.kafka.consumer.domain.model.KafkaOrderedConsumerProperties;
import com.acme.scaffold.kafka.consumer.domain.repository.RecordSource;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 有序消费装配。
 *
 * <p>门禁：{@code kafka.ordered-consumer.enabled=true} 时才注册
 * {@link RecordSource} 与 {@link OrderedKafkaConsumer}——默认关闭使脚手架在
 * 无 Kafka 集群的环境（本地/CI）正常启动。业务处理器经 {@link OrderedRecordHandler}
 * 注入：框架内置 {@code LoggingOrderedRecordHandler} 作为兜底，业务方实现同名接口
 * 并标注 {@code @Primary}（或移除默认实现）即可接管。</p>
 *
 * <p>死信存储装配：{@link PoisonMessageStore} 为<b>独立 Bean（不受门禁控制）</b>——
 * 具备 {@link DSLContext} 时落库（{@link DslPoisonMessageStore}，毒消息持久化到
 * {@code sys_kafka_poison}，重启不丢），否则进程内（{@link InMemoryPoisonMessageStore}）。
 * 独立注册使监控/补偿面（{@code KafkaMonitorService}）在容器关闭或未启用期间仍可
 * 查看与补偿落库死信（存储与容器解耦）；消费容器经端口注入同一实例。</p>
 */
@Configuration
@EnableConfigurationProperties(KafkaOrderedConsumerProperties.class)
public class KafkaOrderedConsumerConfig {

    /**
     * Kafka 拉取源（仅在启用门禁下创建，构造时完成订阅）。
     *
     * @param properties 配置属性
     * @return 记录源
     */
    @Bean
    @ConditionalOnProperty(prefix = "kafka.ordered-consumer", name = "enabled", havingValue = "true")
    public RecordSource kafkaRecordSource(KafkaOrderedConsumerProperties properties) {
        return new KafkaRecordSource(properties);
    }

    /**
     * 毒消息（死信）存储（独立 Bean，不受消费门禁控制）：按数据源可用性择优——
     * 有 {@link DSLContext} 时落库（重启不丢），否则进程内（历史语义兜底）。
     *
     * @param dslProvider DSL 上下文提供者（无数据源环境为空）
     * @return 死信存储端口实现
     */
    @Bean
    public PoisonMessageStore poisonMessageStore(ObjectProvider<DSLContext> dslProvider) {
        DSLContext dsl = dslProvider.getIfAvailable();
        return dsl == null ? new InMemoryPoisonMessageStore() : new DslPoisonMessageStore(dsl);
    }

    /**
     * 有序消费容器（SmartLifecycle，随容器启停）。死信存储经端口注入（与监控面共享同一实例）。
     *
     * @param recordSource    记录源
     * @param handlerProvider 业务处理器提供者（默认日志实现兜底）
     * @param properties      配置属性
     * @param poisonStore     死信存储（独立 Bean，见 {@link #poisonMessageStore}）
     * @return 容器
     */
    @Bean
    @ConditionalOnProperty(prefix = "kafka.ordered-consumer", name = "enabled", havingValue = "true")
    public OrderedKafkaConsumer orderedKafkaConsumer(RecordSource recordSource,
                                                     ObjectProvider<OrderedRecordHandler> handlerProvider,
                                                     KafkaOrderedConsumerProperties properties,
                                                     PoisonMessageStore poisonStore) {
        OrderedRecordHandler handler = handlerProvider.getIfAvailable();
        if (handler == null) {
            throw new IllegalStateException(
                    "未找到 OrderedRecordHandler 实现（框架默认提供 LoggingOrderedRecordHandler，"
                            + "业务方亦可实现同名接口并标注 @Primary 接管）");
        }
        return new OrderedKafkaConsumer(recordSource, handler, properties, poisonStore);
    }
}
