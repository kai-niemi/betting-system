package se.cloudneutral.betting.wallet;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import se.cloudneutral.betting.api.event.BetPlacementEvent;
import se.cloudneutral.betting.api.event.BetSettlementEvent;
import se.cloudneutral.betting.api.event.EventType;
import se.cloudneutral.betting.api.event.RegistrationEvent;
import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.BetSettlementJourney;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wallet.saga.RegistrationProcessor;
import se.cloudneutral.betting.wallet.service.TransferIds;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The wallet's listeners under redelivery, through Kafka. Each duplicate is followed by a marker
 * event with the same key (same partition, processed after it), so once the marker's effect is
 * visible the duplicate has been processed too.
 */
@IntegrationTest
class WalletListenerIdempotencyTest {
    @Autowired
    private KafkaTemplate<Object, Object> kafkaTemplate;

    @Autowired
    private RegistrationProcessor registrationProcessor;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${app.kafka.topic-prefix}")
    private String prefix;

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
    }

    private static RegistrationJourney registration(UUID customerId) {
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEventId(customerId);
        journey.setEntityId(customerId);
        journey.setName("customer-" + customerId);
        journey.setJurisdiction(Jurisdiction.SE);
        journey.setStatus(Status.PENDING);
        return journey;
    }

    /**
     * A customer with the 250.00 welcome bonus, registered directly (not through Kafka).
     */
    private UUID customer() {
        UUID customerId = UUID.randomUUID();
        registrationProcessor.createAccounts(registration(customerId));
        return customerId;
    }

    private static BetPlacementJourney placement(UUID betId, UUID customerId, String stake, Status status) {
        BetPlacementJourney placement = new BetPlacementJourney();
        placement.setEventId(betId);
        placement.setEntityId(betId);
        placement.setCustomerId(customerId);
        placement.setStake(Money.of(stake, Money.USD));
        placement.setStatus(status);
        placement.setOrigin("betting-wagering");
        return placement;
    }

    private void sendPlacement(String key, BetPlacementJourney placement) {
        kafkaTemplate.send(prefix + TopicNames.PLACEMENT, key,
                new BetPlacementEvent(placement.getEventId(), EventType.INSERT, placement));
    }

    private BigDecimal balanceOf(UUID customerId) {
        return jdbc.queryForObject("SELECT sum(balance) FROM account WHERE foreign_id = ?", BigDecimal.class,
                customerId);
    }

    private long transactions(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM transaction WHERE id = ?", Long.class, id);
    }

    private void awaitBooked(UUID transactionId) {
        await().atMost(Duration.ofSeconds(30)).until(() -> transactions(transactionId) == 1);
    }

    /**
     * Runs each send in turn and waits for its reply with the given event id on the reply topic,
     * read from the topic's end as it was before the first send.
     */
    private List<JsonNode> repliesTo(String replyTopic, UUID eventId, List<Runnable> sends) {
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false))) {
            List<TopicPartition> partitions = consumer.partitionsFor(replyTopic).stream()
                    .map(p -> new TopicPartition(replyTopic, p.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToEnd(partitions);
            partitions.forEach(consumer::position); // resolve the end offsets before sending

            List<JsonNode> replies = new ArrayList<>();
            for (Runnable send : sends) {
                send.run();
                int expected = replies.size() + 1;
                await().atMost(Duration.ofSeconds(30)).until(() -> {
                    for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                        JsonNode node = objectMapper.readTree(record.value());
                        // The changefeed delivers at least once: an identical record is a redelivery,
                        // not a reply to the next send
                        if (eventId.toString().equals(node.path("event_id").asText()) && !replies.contains(node)) {
                            replies.add(node);
                        }
                    }
                    return replies.size() >= expected;
                });
            }
            return replies;
        }
    }

    @Test
    void wagerDeliveredTwiceIsBookedOnce() {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        UUID marker = UUID.randomUUID();

        sendPlacement(betId.toString(), placement(betId, customerId, "5.00", Status.PENDING));
        sendPlacement(betId.toString(), placement(betId, customerId, "5.00", Status.PENDING));
        sendPlacement(betId.toString(), placement(marker, customerId, "1.00", Status.PENDING));
        awaitBooked(marker);

        assertThat(transactions(betId)).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("244.00"); // 250 - 5 - 1
    }

    @Test
    void wagerDeliveredTwiceIsRepliedToTwice() {
        // A redelivered request is answered with the recorded outcome. The reply has the same event
        // id as the first one, whose outbox row is still there, so the outbox write must be an
        // upsert: an insert would fail and send the redelivery to the DLT without a reply.
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        Runnable send = () -> sendPlacement(betId.toString(), placement(betId, customerId, "5.00", Status.PENDING));

        List<JsonNode> replies = repliesTo(prefix + TopicNames.WALLET_PLACEMENT, betId, List.of(send, send));

        assertThat(replies).hasSize(2);
        assertThat(replies).allSatisfy(reply ->
                assertThat(reply.path("payload").path("status").asText()).isEqualTo("approved"));
        assertThat(replies.get(1).path("event_type").asText()).isEqualTo("update");
        assertThat(replies.get(1).path("payload").path("statusDetail").asText()).isEqualTo("Replayed: APPROVED");
        assertThat(transactions(betId)).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("245.00"); // 250 - 5, once
    }

    @Test
    void rollbackDeliveredTwiceIsReversedOnce() {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        UUID marker = UUID.randomUUID();
        sendPlacement(betId.toString(), placement(betId, customerId, "5.00", Status.PENDING));
        awaitBooked(betId);

        sendPlacement(betId.toString(), placement(betId, customerId, "5.00", Status.ROLLBACK));
        sendPlacement(betId.toString(), placement(betId, customerId, "5.00", Status.ROLLBACK));
        sendPlacement(betId.toString(), placement(marker, customerId, "1.00", Status.PENDING));
        awaitBooked(marker);

        assertThat(transactions(TransferIds.reversalOf(betId))).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("249.00"); // 250 - 5 + 5 - 1
    }

    @Test
    void payoutDeliveredTwiceIsPaidOnce() {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        UUID settlementId = SagaIds.settlementIdOf(betId);
        UUID marker = UUID.randomUUID();

        for (int i = 0; i < 2; i++) {
            BetSettlementJourney settlement = new BetSettlementJourney();
            settlement.setEventId(settlementId);
            settlement.setEntityId(betId);
            settlement.setCustomerId(customerId);
            settlement.setPayout(Money.of("30.00", Money.USD));
            settlement.setStatus(Status.PENDING);
            kafkaTemplate.send(prefix + TopicNames.SETTLEMENT, betId.toString(),
                    new BetSettlementEvent(settlementId, EventType.INSERT, settlement));
        }
        BetSettlementJourney markerPayout = new BetSettlementJourney();
        markerPayout.setEventId(marker);
        markerPayout.setEntityId(UUID.randomUUID());
        markerPayout.setCustomerId(customerId);
        markerPayout.setPayout(Money.of("1.00", Money.USD));
        markerPayout.setStatus(Status.PENDING);
        kafkaTemplate.send(prefix + TopicNames.SETTLEMENT, betId.toString(),
                new BetSettlementEvent(marker, EventType.INSERT, markerPayout));
        awaitBooked(marker);

        assertThat(transactions(settlementId)).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("281.00"); // 250 + 30 + 1
    }

    @Test
    void payoutDeliveredTwiceIsConfirmedTwice() {
        // The coordinator re-sends an unconfirmed payout until it sees a confirmation, so a
        // duplicate request must produce a reply too, even though nothing is booked the second time
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        UUID settlementId = SagaIds.settlementIdOf(betId);
        List<Runnable> sends = new ArrayList<>();
        for (int delivery = 1; delivery <= 2; delivery++) {
            BetSettlementJourney settlement = new BetSettlementJourney();
            settlement.setEventId(settlementId);
            settlement.setEntityId(betId);
            settlement.setCustomerId(customerId);
            settlement.setPayout(Money.of("30.00", Money.USD));
            settlement.setStatus(Status.PENDING);
            settlement.setStatusDetail("Payout re-sent, attempt " + delivery);
            sends.add(() -> kafkaTemplate.send(prefix + TopicNames.SETTLEMENT, betId.toString(),
                    new BetSettlementEvent(settlementId, EventType.INSERT, settlement)));
        }

        List<JsonNode> replies = repliesTo(prefix + TopicNames.WALLET_SETTLEMENT, settlementId, sends);

        assertThat(replies).hasSize(2);
        assertThat(replies).allSatisfy(reply ->
                assertThat(reply.path("payload").path("status").asText()).isEqualTo("approved"));
        // The second reply rewrites the same outbox row (id = settlement id) with the same payload;
        // the changefeed still emits it, as an update
        assertThat(replies.get(1).path("payload")).isEqualTo(replies.get(0).path("payload"));
        assertThat(replies.get(1).path("event_type").asText()).isEqualTo("update");
        assertThat(transactions(settlementId)).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("280.00"); // 250 + 30, once
    }

    private void sendRegistrationTwiceThenMarker(UUID customerId, UUID marker) {
        for (int i = 0; i < 2; i++) {
            kafkaTemplate.send(prefix + TopicNames.REGISTRATION, customerId.toString(),
                    new RegistrationEvent(customerId, EventType.INSERT, registration(customerId)));
        }
        kafkaTemplate.send(prefix + TopicNames.REGISTRATION, customerId.toString(),
                new RegistrationEvent(marker, EventType.INSERT, registration(marker)));
        awaitBooked(marker);
    }

    @Test
    void registrationDeliveredTwiceGrantsTheBonusOnce() {
        UUID customerId = UUID.randomUUID();
        UUID marker = UUID.randomUUID();

        sendRegistrationTwiceThenMarker(customerId, marker);

        assertThat(transactions(customerId)).isOne(); // bonus transaction id = customer id
        assertThat(balanceOf(customerId)).isEqualByComparingTo("250.00");
    }

    @Test
    void registrationDeliveredTwiceIsRepliedToTwice() {
        // As for a wager: the replayed reply rewrites the first reply's outbox row (same event id)
        UUID customerId = UUID.randomUUID();
        Runnable send = () -> kafkaTemplate.send(prefix + TopicNames.REGISTRATION, customerId.toString(),
                new RegistrationEvent(customerId, EventType.INSERT, registration(customerId)));

        List<JsonNode> replies = repliesTo(prefix + TopicNames.WALLET_REGISTRATION, customerId, List.of(send, send));

        assertThat(replies).hasSize(2);
        assertThat(replies).allSatisfy(reply ->
                assertThat(reply.path("payload").path("status").asText()).isEqualTo("approved"));
        assertThat(replies.get(1).path("event_type").asText()).isEqualTo("update");
        assertThat(replies.get(1).path("payload").path("statusDetail").asText()).isEqualTo("Replayed: APPROVED");
        assertThat(transactions(customerId)).isOne(); // bonus transaction id = customer id
    }

    @Test
    void registrationDeliveredTwiceOpensOneCustomerAccount() {
        // account.foreign_id isn't unique; createCustomerAccount looks the account up first (and
        // SERIALIZABLE covers concurrent deliveries), so the redelivery finds the existing account
        UUID customerId = UUID.randomUUID();
        UUID marker = UUID.randomUUID();

        sendRegistrationTwiceThenMarker(customerId, marker);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM account WHERE foreign_id = ?", Long.class, customerId))
                .isOne();
    }
}
