package se.cloudneutral.betting.customer;

import java.time.Duration;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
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
import se.cloudneutral.betting.api.event.RegistrationEvent;
import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.http.WebConstants;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.AbstractWebTest;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.customer.saga.SagaReaper;
import se.cloudneutral.betting.customer.service.RegistrationService;
import se.cloudneutral.betting.customer.service.SpendingBudgetService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The customer service through Kafka: the placement step under redelivery, the registration
 * saga's decision listener under duplicate replies and the registration reaper.
 */
@IntegrationTest
class CustomerSagaTest extends AbstractWebTest {
    @Autowired
    private KafkaTemplate<Object, Object> kafkaTemplate;

    @Autowired
    private SagaReaper sagaReaper;

    @Autowired
    private RegistrationService registrationService;

    @Autowired
    private DataSource dataSource;

    @Value("${app.kafka.topic-prefix}")
    private String prefix;

    private JdbcTemplate jdbc;

    private final ListAppender<ILoggingEvent> registrationLog = new ListAppender<>();

    private final Logger registrationLogger = (Logger) LoggerFactory.getLogger(RegistrationService.class);

    @BeforeEach
    void setUpJdbc() {
        jdbc = new JdbcTemplate(dataSource);
        registrationLog.start();
        registrationLogger.addAppender(registrationLog);
    }

    @AfterEach
    void detach() {
        registrationLogger.detachAppender(registrationLog);
    }

    private long logged(UUID customerId, String prefixOfMessage) {
        return registrationLog.list.stream()
                .filter(e -> e.getFormattedMessage().startsWith(prefixOfMessage))
                .filter(e -> e.getFormattedMessage().contains(customerId.toString()))
                .count();
    }

    private UUID register() throws Exception {
        String location = mvc.perform(post("/api/customer/registration")
                        .header(WebConstants.HEADER_IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"operatorId":"%s","email":"saga.%s@betting.com","name":"Ada Lovelace","jurisdiction":"se"}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID().toString().substring(0, 8))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getHeader("Location");
        return UUID.fromString(location.substring(location.lastIndexOf('/') + 1));
    }

    private String customerStatus(UUID customerId) {
        return jdbc.queryForObject("SELECT status FROM customer WHERE id = ?", String.class, customerId);
    }

    private String sagaState(UUID customerId) {
        return jdbc.queryForObject("SELECT state FROM saga WHERE id = ? AND type = 'registration'", String.class,
                customerId);
    }

    private static RegistrationEvent registrationReply(UUID customerId, Status status, String origin) {
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEventId(customerId);
        journey.setEntityId(customerId);
        journey.setStatus(status);
        journey.setOrigin(origin);
        journey.setStatusDetail(origin + " " + status);
        return new RegistrationEvent(customerId, EventType.INSERT, journey);
    }

    // --- registration saga

    @Test
    void duplicateRegistrationRepliesAreDecidedOnce() throws Exception {
        UUID customerId = register();
        assertThat(sagaState(customerId)).isEqualTo("AWAITING_REPLIES");

        // Two copies of each reply: the join emits four pairs, the listener decides once
        for (int i = 0; i < 2; i++) {
            kafkaTemplate.send(prefix + TopicNames.WALLET_REGISTRATION, customerId.toString(),
                    registrationReply(customerId, Status.APPROVED, "wallet-service"));
            kafkaTemplate.send(prefix + TopicNames.WAGERING_REGISTRATION, customerId.toString(),
                    registrationReply(customerId, Status.APPROVED, "betting-wagering"));
        }

        await().atMost(Duration.ofSeconds(30)).until(() -> logged(customerId, "Registration replies ignored") == 3);
        assertThat(logged(customerId, "Registration decided")).isOne();
        assertThat(customerStatus(customerId)).isEqualTo("APPROVED");
        assertThat(sagaState(customerId)).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT payload ->> 'status' FROM outbox WHERE id = ?", String.class,
                SagaIds.decisionIdOf(customerId))).isEqualTo("approved");
    }

    @Test
    void reaperRollsBackARegistrationWithoutReplies() throws Exception {
        UUID customerId = register();
        jdbc.update("UPDATE saga SET deadline = now() - INTERVAL '1 minute' WHERE id = ? AND type = 'registration'",
                customerId);

        sagaReaper.reap();

        assertThat(sagaState(customerId)).isEqualTo("ROLLBACK");
        assertThat(customerStatus(customerId)).isEqualTo("ROLLBACK");
        assertThat(jdbc.queryForObject("SELECT payload ->> 'statusDetail' FROM outbox WHERE id = ?", String.class,
                SagaIds.decisionIdOf(customerId))).isEqualTo("Timed out waiting for replies");
        // Stored on the customer and served with it
        mvc.perform(get("/api/customer/{id}", customerId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statusDetail").value("Timed out waiting for replies"));

        // Replies after the timeout are ignored
        assertThat(registrationService.confirmRegistration(
                registrationReply(customerId, Status.APPROVED, "wallet-service"),
                registrationReply(customerId, Status.APPROVED, "betting-wagering"))).isEmpty();
        assertThat(customerStatus(customerId)).isEqualTo("ROLLBACK");
    }

    // --- placement step (participant)

    private UUID approvedCustomer() {
        UUID customerId = UUID.randomUUID();
        jdbc.update("INSERT INTO customer (id, email, name, jurisdiction, status, spending_budget_amount, "
                    + "spending_budget_currency) VALUES (?, ?, 'Ada', 'SE', 'APPROVED', 1000.00, 'USD')",
                customerId, "budget." + customerId + "@betting.com");
        return customerId;
    }

    private void sendPlacement(String key, UUID betId, UUID customerId, String stake) {
        BetPlacementJourney placement = new BetPlacementJourney();
        placement.setEventId(betId);
        placement.setEntityId(betId);
        placement.setCustomerId(customerId);
        placement.setStake(Money.of(stake, Money.USD));
        placement.setStatus(Status.PENDING);
        placement.setOrigin("betting-wagering");
        kafkaTemplate.send(prefix + TopicNames.PLACEMENT, key,
                new BetPlacementEvent(betId, EventType.INSERT, placement));
    }

    private String stepOutcome(UUID betId) {
        return jdbc.query("SELECT outcome FROM saga_step WHERE saga_id = ? AND step = ?",
                rs -> rs.next() ? rs.getString(1) : null, betId, SpendingBudgetService.PLACEMENT_STEP);
    }

    @Test
    void redeliveredPlacementTakesCreditsOnce() {
        UUID customerId = approvedCustomer();
        UUID betId = UUID.randomUUID();
        UUID marker = UUID.randomUUID();

        // 600 of a 1000 budget, twice; then 400, which fits only if the 600 was taken once
        sendPlacement(betId.toString(), betId, customerId, "600.00");
        sendPlacement(betId.toString(), betId, customerId, "600.00");
        sendPlacement(betId.toString(), marker, customerId, "400.00");

        await().atMost(Duration.ofSeconds(30)).until(() -> stepOutcome(marker) != null);
        assertThat(stepOutcome(betId)).isEqualTo("APPROVED");
        assertThat(stepOutcome(marker)).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE id = ?", Long.class, betId)).isOne();
    }
}
