package se.cloudneutral.betting.wallet;

import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.OutboxOperation;
import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.core.annotation.TransactionMandatory;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wallet.saga.BettingProcessor;
import se.cloudneutral.betting.wallet.saga.RegistrationProcessor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The outbox row is written in the same transaction as the state change, so a failure
 * after the write leaves no row, and a success leaves exactly one. The probe uses an aggregate type
 * no changefeed selects, so nothing is published.
 */
@IntegrationTest
class OutboxAtomicityTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class Probes {
        @Bean
        OutboxProbe outboxProbe() {
            return new OutboxProbe();
        }

        @Bean
        OutboxCaller outboxCaller(OutboxProbe probe) {
            return new OutboxCaller(probe);
        }
    }

    public static class OutboxProbe {
        @TransactionMandatory
        @OutboxOperation(aggregateType = "atomicity-probe")
        public Map<String, Object> write(UUID id) {
            return Map.of("eventId", id, "entityId", id);
        }
    }

    public static class OutboxCaller {
        private final OutboxProbe probe;

        public OutboxCaller(OutboxProbe probe) {
            this.probe = probe;
        }

        @TransactionBoundary
        public void writeThenFail(UUID id) {
            probe.write(id); // the outbox row is written here ...
            throw new IllegalStateException("failure after the outbox write"); // ... and rolled back here
        }

        @TransactionBoundary
        public void writeAndCommit(UUID id) {
            probe.write(id);
        }
    }

    @Autowired
    private OutboxCaller caller;

    @Autowired
    private RegistrationProcessor registrationProcessor;

    @Autowired
    private BettingProcessor bettingProcessor;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
    }

    private long outboxRows(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM outbox WHERE id = ?", Long.class, id);
    }

    @Test
    void failureAfterTheWriteLeavesNoOutboxRow() {
        UUID id = UUID.randomUUID();

        assertThatThrownBy(() -> caller.writeThenFail(id))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("failure after the outbox write");

        assertThat(outboxRows(id)).isZero();
    }

    @Test
    void successLeavesExactlyOneRowWithTheAggregateType() {
        UUID id = UUID.randomUUID();

        caller.writeAndCommit(id);

        assertThat(outboxRows(id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT aggregate_type FROM outbox WHERE id = ?", String.class, id))
                .isEqualTo("atomicity-probe");
    }

    @Test
    void sagaStepWritesOneOutboxRowWithItsReply() {
        RegistrationJourney registration = new RegistrationJourney();
        registration.setEventId(UUID.randomUUID());
        registration.setEntityId(registration.getEventId());
        registration.setName("outbox-customer");
        registration.setJurisdiction(Jurisdiction.SE);
        registration.setStatus(Status.PENDING);
        registrationProcessor.createAccounts(registration);

        BetPlacementJourney placement = new BetPlacementJourney();
        placement.setEventId(UUID.randomUUID());
        placement.setEntityId(placement.getEventId());
        placement.setCustomerId(registration.getEntityId());
        placement.setRaceId(UUID.randomUUID());
        placement.setStake(Money.of("5.00", Money.USD));
        placement.setStatus(Status.PENDING);
        bettingProcessor.placeWager(placement);

        assertThat(outboxRows(placement.getEventId())).isEqualTo(1);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT aggregate_type, payload->>'status' AS status, payload->>'origin' AS origin "
                + "FROM outbox WHERE id = ?", placement.getEventId());
        assertThat(row).containsEntry("aggregate_type", "placement")
                .containsEntry("status", "approved") // Status serialises in lower case
                .containsEntry("origin", "wallet-service");
    }
}
