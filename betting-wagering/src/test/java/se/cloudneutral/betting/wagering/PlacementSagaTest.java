package se.cloudneutral.betting.wagering;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import se.cloudneutral.betting.api.event.BetPlacementEvent;
import se.cloudneutral.betting.api.event.EventType;
import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.WebConstants;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.AbstractWebTest;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wagering.saga.SagaReaper;
import se.cloudneutral.betting.wagering.service.BetPlacementService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The placement saga against the database and Kafka: the saga row is written with the
 * bet; participant replies are paired by the pure join and decided by the listener, which writes the
 * decision to the outbox under its own id; duplicates change nothing; the reaper rolls back a placement
 * whose replies never came.
 */
@IntegrationTest
class PlacementSagaTest extends AbstractWebTest {
    @Autowired
    private DataSource dataSource;

    @Autowired
    private KafkaTemplate<Object, Object> kafkaTemplate;

    @Autowired
    private BetPlacementService betPlacementService;

    @Autowired
    private SagaReaper sagaReaper;

    @Value("${app.kafka.topic-prefix}")
    private String prefix;

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUpJdbc() {
        jdbc = new JdbcTemplate(dataSource);
    }

    private UUID placeBet() throws Exception {
        UUID raceId = jdbc.queryForObject("SELECT id FROM race WHERE outcome = 'PENDING' LIMIT 1", UUID.class);
        String location = mvc.perform(post("/api/placement")
                        .header(WebConstants.HEADER_IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerId":"%s","raceId":"%s","stake":{"amount":5.00,"currency":"USD"},"betType":"win"}
                                """.formatted(UUID.randomUUID(), raceId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getHeader("Location");
        return UUID.fromString(location.substring(location.lastIndexOf('/') + 1));
    }

    private BetPlacementEvent reply(UUID betId, Status status, String origin) {
        BetPlacementJourney journey = new BetPlacementJourney();
        journey.setEventId(betId);
        journey.setEntityId(betId);
        journey.setStatus(status);
        journey.setOrigin(origin);
        journey.setStake(Money.of("5.00", Money.USD));
        journey.setJurisdiction(Jurisdiction.SE);
        journey.setCustomerName("alice");
        journey.setStatusDetail(origin + " " + status);
        return new BetPlacementEvent(betId, EventType.INSERT, journey);
    }

    private String sagaState(UUID betId) {
        return jdbc.queryForObject("SELECT state FROM saga WHERE id = ? AND type = 'placement'", String.class, betId);
    }

    private String placementStatus(UUID betId) {
        return jdbc.queryForObject("SELECT placement_status FROM bet WHERE id = ?", String.class, betId);
    }

    private long outboxRows(UUID eventId) {
        return jdbc.queryForObject("SELECT count(*) FROM outbox WHERE id = ?", Long.class, eventId);
    }

    @Test
    void placementStartsASagaWithASevenMinuteDeadline() throws Exception {
        Instant before = Instant.now();
        UUID betId = placeBet();

        assertThat(sagaState(betId)).isEqualTo("AWAITING_REPLIES");
        Instant deadline = jdbc.queryForObject("SELECT deadline FROM saga WHERE id = ?", java.sql.Timestamp.class,
                        betId)
                .toInstant();
        assertThat(deadline).isBetween(before.plus(Duration.ofMinutes(7)), Instant.now().plus(Duration.ofMinutes(7)));
        assertThat(outboxRows(betId)).isOne(); // the request
    }

    @Test
    void repliesThroughKafkaAreJoinedAndDecidedOnce() throws Exception {
        UUID betId = placeBet();

        kafkaTemplate.send(prefix + TopicNames.WALLET_PLACEMENT, betId.toString(),
                reply(betId, Status.APPROVED, "wallet-service"));
        kafkaTemplate.send(prefix + TopicNames.CUSTOMER_PLACEMENT, betId.toString(),
                reply(betId, Status.REJECTED, "customer-service"));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(placementStatus(betId)).isEqualTo("ROLLBACK"));
        assertThat(sagaState(betId)).isEqualTo("ROLLBACK");
        // The rejecting participant's reason, stored on the bet and served with it
        assertThat(jdbc.queryForObject("SELECT placement_status_detail FROM bet WHERE id = ?", String.class, betId))
                .isEqualTo("customer-service REJECTED");
        mvc.perform(get("/api/bet/{id}", betId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.placementStatusDetail").value("customer-service REJECTED"));
        // The decision has its own outbox row; the request row is still there
        UUID decisionId = SagaIds.decisionIdOf(betId);
        assertThat(
                jdbc.queryForObject("SELECT payload ->> 'status' FROM outbox WHERE id = ?", String.class, decisionId))
                .isEqualTo("rollback");
        assertThat(outboxRows(betId)).isOne();

        // A duplicate pair (redelivery) changes nothing
        assertThat(betPlacementService.confirmPlacement(reply(betId, Status.APPROVED, "wallet-service"),
                reply(betId, Status.APPROVED, "customer-service"))).isEmpty();
        assertThat(placementStatus(betId)).isEqualTo("ROLLBACK");
    }

    @Test
    void reaperRollsBackAPlacementWithoutReplies() throws Exception {
        UUID betId = placeBet();
        jdbc.update("UPDATE saga SET deadline = now() - INTERVAL '1 minute' WHERE id = ? AND type = 'placement'",
                betId);

        sagaReaper.reap();

        assertThat(sagaState(betId)).isEqualTo("ROLLBACK");
        assertThat(placementStatus(betId)).isEqualTo("ROLLBACK");
        assertThat(jdbc.queryForObject("SELECT payload ->> 'statusDetail' FROM outbox WHERE id = ?", String.class,
                SagaIds.decisionIdOf(betId))).isEqualTo("Timed out waiting for replies");

        // Replies arriving after the timeout are ignored
        assertThat(betPlacementService.confirmPlacement(reply(betId, Status.APPROVED, "wallet-service"),
                reply(betId, Status.APPROVED, "customer-service"))).isEmpty();
        assertThat(placementStatus(betId)).isEqualTo("ROLLBACK");
    }

    @Test
    void reaperHandlesEachSagaInItsOwnTransaction() throws Exception {
        UUID failing = placeBet();
        UUID healthy = placeBet();
        jdbc.update("UPDATE saga SET deadline = now() - INTERVAL '1 minute' WHERE id IN (?, ?) AND type = 'placement'",
                failing, healthy);
        // rollbackExpired fails after its CAS for this one (saga without bet)
        jdbc.update("DELETE FROM bet WHERE id = ?", failing);

        sagaReaper.reap();

        // The failing saga's CAS was rolled back with its own transaction; the other one committed
        assertThat(sagaState(failing)).isEqualTo("AWAITING_REPLIES");
        assertThat(outboxRows(SagaIds.decisionIdOf(failing))).isZero();
        assertThat(sagaState(healthy)).isEqualTo("ROLLBACK");
        assertThat(outboxRows(SagaIds.decisionIdOf(healthy))).isOne();

        // Not due again in later tests
        jdbc.update("UPDATE saga SET state = 'ROLLBACK' WHERE id = ? AND type = 'placement'", failing);
    }

    @Test
    void duplicateRepliesThroughTheJoinAreDecidedOnce() throws Exception {
        UUID betId = placeBet();
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        Logger serviceLogger = (Logger) LoggerFactory.getLogger(BetPlacementService.class);
        log.start();
        serviceLogger.addAppender(log);
        try {
            // Two copies of each reply: the join emits four pairs, the listener decides once
            for (int i = 0; i < 2; i++) {
                kafkaTemplate.send(prefix + TopicNames.WALLET_PLACEMENT, betId.toString(),
                        reply(betId, Status.APPROVED, "wallet-service"));
                kafkaTemplate.send(prefix + TopicNames.CUSTOMER_PLACEMENT, betId.toString(),
                        reply(betId, Status.APPROVED, "customer-service"));
            }

            await().atMost(Duration.ofSeconds(30)).until(() -> count(log, "Placement replies ignored", betId) == 3);
            assertThat(count(log, "Bet placement decided", betId)).isOne();
            assertThat(placementStatus(betId)).isEqualTo("APPROVED");
        } finally {
            serviceLogger.detachAppender(log);
        }
    }

    private static long count(ListAppender<ILoggingEvent> log, String message, UUID betId) {
        return log.list.stream()
                .filter(e -> e.getFormattedMessage().startsWith(message))
                .filter(e -> e.getFormattedMessage().contains(betId.toString()))
                .count();
    }

    @Test
    void unreadableStreamsInputIsSkippedAndTheNextPlacementIsDecided() throws Exception {
        // LogAndContinueExceptionHandler skips a record the join can't read
        UUID betId = placeBet();
        try (KafkaProducer<String, String> raw = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class))) {
            raw.send(new ProducerRecord<>(prefix + TopicNames.WALLET_PLACEMENT, betId.toString(), "{not json"));
            raw.flush();
        }

        kafkaTemplate.send(prefix + TopicNames.WALLET_PLACEMENT, betId.toString(),
                reply(betId, Status.APPROVED, "wallet-service"));
        kafkaTemplate.send(prefix + TopicNames.CUSTOMER_PLACEMENT, betId.toString(),
                reply(betId, Status.APPROVED, "customer-service"));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(placementStatus(betId)).isEqualTo("APPROVED"));
    }
}
