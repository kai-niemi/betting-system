package se.cloudneutral.betting.wallet;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.test.IntegrationTest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The outbox claim in DESIGN.md, end to end. A committed outbox write reaches its Kafka topic
 * through the changefeed with the projected fields; a rolled-back write never does. "Never" is
 * asserted against a later committed write on the same changefeed, not with a fixed wait.
 */
@IntegrationTest
class CdcEndToEndTest {
    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    @Value("${app.kafka.topic-prefix}")
    private String prefix;

    private static BetPlacementJourney reply(UUID betId) {
        BetPlacementJourney journey = new BetPlacementJourney();
        journey.setEventId(betId);
        journey.setEntityId(betId);
        journey.setCustomerId(UUID.randomUUID());
        journey.setStake(Money.of("5.00", Money.USD));
        journey.setStatus(Status.REJECTED);
        journey.setOrigin("cdc-test");
        return journey;
    }

    @Test
    void committedOutboxWriteIsPublishedAndARolledBackOneIsNot() {
        String topic = prefix + TopicNames.WALLET_PLACEMENT;
        UUID rolledBack = UUID.randomUUID();
        UUID committed = UUID.randomUUID();

        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false))) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(p -> new TopicPartition(topic, p.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToEnd(partitions);
            partitions.forEach(consumer::position); // resolve the end offsets before writing

            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.executeWithoutResult(status -> {
                outboxRepository.writeEvent(reply(rolledBack), "placement");
                status.setRollbackOnly();
            });
            tx.executeWithoutResult(status -> outboxRepository.writeEvent(reply(committed), "placement"));

            List<JsonNode> seen = new ArrayList<>();
            await().atMost(Duration.ofSeconds(30)).until(() -> {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    seen.add(objectMapper.readTree(record.value()));
                }
                return seen.stream().anyMatch(n -> committed.toString().equals(n.path("event_id").asText()));
            });

            JsonNode record = seen.stream()
                    .filter(n -> committed.toString().equals(n.path("event_id").asText()))
                    .findFirst().orElseThrow();
            assertThat(record.path("aggregate_id").asText()).isEqualTo(committed.toString());
            assertThat(record.path("event_type").asText()).isEqualTo("insert");
            assertThat(record.path("payload").path("status").asText()).isEqualTo("rejected");
            assertThat(record.path("payload").path("origin").asText()).isEqualTo("cdc-test");

            assertThat(seen).noneMatch(n -> rolledBack.toString().equals(n.path("event_id").asText()));
        }
    }
}
