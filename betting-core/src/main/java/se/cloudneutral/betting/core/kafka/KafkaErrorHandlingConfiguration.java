package se.cloudneutral.betting.core.kafka;

import java.util.Map;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.kafka.autoconfigure.KafkaConfigBuilder;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.util.backoff.FixedBackOff;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * A saga record a listener can't process is not skipped silently. After two quick retries
 * (transient SQL errors are already retried inside {@code @TransactionBoundary}) it is published to
 * {@code <topic>.DLT} with the exception in its headers, counted in {@code saga.dlt.records}, and the
 * partition moves on. Records that can't be deserialized (see {@code ErrorHandlingDeserializer} in
 * application.yml) go to the DLT at once, with their original bytes. Spring Boot wires the
 * {@link CommonErrorHandler} bean into every listener container.
 * <p>
 * A saga whose record ends on the DLT doesn't hang: its coordinator's reaper rolls it back (or
 * re-sends the payout) at the deadline.
 */
@Configuration(proxyBeanMethods = false)
public class KafkaErrorHandlingConfiguration {
    public static final String DLT_SUFFIX = ".DLT";

    public static final String DLT_COUNTER = "saga.dlt.records";

    private static final Logger logger = LoggerFactory.getLogger(KafkaErrorHandlingConfiguration.class);

    @Bean
    public CommonErrorHandler sagaListenerErrorHandler(KafkaProperties kafkaProperties, MeterRegistry meterRegistry) {
        Map<String, Object> producerConfig = KafkaConfigBuilder.of(kafkaProperties).producer().build();
        producerConfig.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);

        // Raw bytes for records that couldn't be deserialized, JSON for everything else
        DefaultKafkaProducerFactory<Object, Object> producerFactory = new DefaultKafkaProducerFactory<>(producerConfig);
        producerFactory.setValueSerializer(new DelegatingByTypeSerializer(
                Map.of(byte[].class, new ByteArraySerializer(), Object.class, new JacksonJsonSerializer<>()), true));

        DeadLetterPublishingRecoverer dlt = new DeadLetterPublishingRecoverer(new KafkaTemplate<>(producerFactory),
                // Any partition: the DLT may have fewer partitions than the source topic
                (record, ex) -> new TopicPartition(record.topic() + DLT_SUFFIX, -1));

        DefaultErrorHandler errorHandler = new DefaultErrorHandler((record, ex) -> {
            Counter.builder(DLT_COUNTER)
                    .description("Saga records published to a dead-letter topic")
                    .tag("topic", record.topic())
                    .register(meterRegistry)
                    .increment();
            logger.error("Saga record sent to {}{} after failing: {}-{}@{}", record.topic(), DLT_SUFFIX,
                    record.topic(), record.partition(), record.offset(), ex);
            dlt.accept(record, ex);
        }, new FixedBackOff(200L, 2L));
        return errorHandler;
    }
}
