package com.acme.scaffold.kafka.gateway.adapter;

import com.acme.scaffold.common.messaging.bus.ProduceResult;
import com.acme.scaffold.common.messaging.domain.Tier;
import com.acme.scaffold.kafka.gateway.domain.repository.RecordSender;
import java.util.concurrent.ExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;

import org.apache.kafka.clients.producer.RecordMetadata;

/**
 * 真实 Kafka 发送器（包裹 {@link KafkaProducer}）。
 *
 * <p>同步 get 结算（网关双写对延迟不敏感，且需确切的 accepted/rejected 语义驱动计数）。
 * 故障统一转为 {@link ProduceResult#rejected} 而非抛出，保证热路径稳定（§2.3）。
 */
@Slf4j
public final class KafkaRecordSender implements RecordSender {

    private final KafkaProducer<byte[], byte[]> producer;

    public KafkaRecordSender(KafkaProducer<byte[], byte[]> producer) {
        this.producer = producer;
    }

    @Override
    public ProduceResult send(Tier tier, String topic, int partition, byte[] key, byte[] value) {
        try {
            RecordMetadata md = producer.send(new ProducerRecord<>(topic, partition, key, value)).get();
            return ProduceResult.confirmed(topic, md.partition(), md.offset());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ProduceResult.rejected(topic, "INTERRUPTED", e.getMessage());
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            return ProduceResult.rejected(topic, "SEND_FAILED", cause == null ? e.getMessage() : cause.getMessage());
        }
    }

    @Override
    public void flush(long timeoutMs) {
        if (timeoutMs <= 0) {
            return;
        }
        // KafkaProducer.flush() 无超时且可无限阻塞；网关优雅退出用限时 join 保障
        // MessageBus.flush(timeoutMs) 与 DrainState 的「超时强制退出」护栏生效
        Thread flusher = new Thread(() -> {
            try {
                producer.flush();
            } catch (RuntimeException e) {
                log.warn("Kafka producer flush failed during drain", e);
            }
        }, "kafka-producer-flush");
        flusher.setDaemon(true);
        flusher.start();
        try {
            flusher.join(timeoutMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        producer.close();
    }
}
