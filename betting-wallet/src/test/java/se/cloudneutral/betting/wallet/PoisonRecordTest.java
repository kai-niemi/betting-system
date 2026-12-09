package se.cloudneutral.betting.wallet;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;

import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.kafka.KafkaErrorHandlingConfiguration;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wallet.saga.RegistrationProcessor;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Records the wallet's placement listener can't process land on {@code <topic>.DLT}, are
 * counted, and don't block the partition: a valid record after them (same key, same partition) is
 * still processed. A valid but invalid placement (negative stake) is answered REJECTED instead.
 */
@IntegrationTest
class PoisonRecordTest {
    @Autowired
    private RegistrationProcessor registrationProcessor;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private DataSource dataSource;

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    @Value("${app.kafka.topic-prefix}")
    private String prefix;

    private JdbcTemplate jdbc;

    private KafkaProducer<String, String> producer;

    private String topic;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        topic = prefix + TopicNames.PLACEMENT;
        producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class));
    }

    @AfterEach
    void tearDown() {
        producer.close();
    }

    private UUID customer() {
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEntityId(UUID.randomUUID());
        journey.setEventId(journey.getEntityId());
        journey.setName("poison-" + journey.getEntityId());
        journey.setJurisdiction(Jurisdiction.SE);
        journey.setStatus(Status.PENDING);
        registrationProcessor.createAccounts(journey);
        return journey.getEntityId();
    }

    private static String placement(UUID betId, UUID customerId, String stake, String eventType) {
        return """
                {"event_id":"%1$s","aggregate_id":"%1$s","event_type":"%4$s","payload":{"eventId":"%1$s",
                "entityId":"%1$s","customerId":"%2$s","stake":{"amount":%3$s,"currency":"USD"},
                "status":"pending","origin":"betting-wagering"}}
                """.formatted(betId, customerId, stake, eventType);
    }

    private void send(String key, String value) {
        producer.send(new ProducerRecord<>(topic, key, value));
        producer.flush();
    }

    private double dltCount() {
        Counter counter = meterRegistry.find(KafkaErrorHandlingConfiguration.DLT_COUNTER).tag("topic", topic).counter();
        return counter == null ? 0 : counter.count();
    }

    private List<ConsumerRecord<String, String>> dltRecords() {
        String dlt = topic + KafkaErrorHandlingConfiguration.DLT_SUFFIX;
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false))) {
            List<TopicPartition> partitions = consumer.partitionsFor(dlt).stream()
                    .map(p -> new TopicPartition(dlt, p.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            List<ConsumerRecord<String, String>> records = new ArrayList<>();
            while (partitions.stream().anyMatch(p -> consumer.position(p) < end.get(p))) {
                consumer.poll(Duration.ofMillis(500)).forEach(records::add);
            }
            return records;
        }
    }

    private long transactions(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM transaction WHERE id = ?", Long.class, id);
    }

    @Test
    void poisonRecordsGoToTheDeadLetterTopicAndThePartitionMovesOn() {
        UUID customerId = customer();
        String key = UUID.randomUUID().toString();
        double before = dltCount();
        UUID marker = UUID.randomUUID();

        // (a) not JSON, (b) an unknown event_type, (c) readable but failing in the listener (no payload)
        producer.send(new ProducerRecord<>(topic, key, "not json at all"));
        producer.send(new ProducerRecord<>(topic, key, placement(UUID.randomUUID(), customerId, "5.00", "upsert-ish")));
        producer.send(new ProducerRecord<>(topic, key, """
                {"event_id":"%s","event_type":"insert","payload":null}""".formatted(UUID.randomUUID())));
        // then a valid placement on the same partition
        send(key, placement(marker, customerId, "5.00", "insert"));

        await().atMost(Duration.ofSeconds(30)).until(() -> transactions(marker) == 1);
        assertThat(dltCount() - before).isEqualTo(3.0);
        // The record that couldn't be deserialized keeps its original bytes on the DLT
        assertThat(dltRecords()).filteredOn(record -> key.equals(record.key()))
                .extracting(ConsumerRecord::value)
                .hasSize(3)
                .contains("not json at all");
    }

    @Test
    void invalidPlacementIsRejectedNotDeadLettered() {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        double before = dltCount();

        send(betId.toString(), placement(betId, customerId, "-5.00", "insert"));

        await().atMost(Duration.ofSeconds(30)).until(() ->
                jdbc.queryForList("SELECT payload ->> 'status' FROM outbox WHERE id = ?", String.class, betId)
                        .contains("rejected"));
        assertThat(transactions(betId)).isZero();
        assertThat(dltCount()).isEqualTo(before);
    }
}
