package se.cloudneutral.betting.wagering;

import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

import se.cloudneutral.betting.api.event.BetPlacementEvent;
import se.cloudneutral.betting.api.event.EventType;
import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.http.AbstractJourney;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wagering.service.BetPlacementService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/**
 * The decision is committed and published in one transaction. If writing the decision to
 * the outbox fails after the saga's compare-and-set, nothing of the decision survives, and the
 * redelivered reply pair decides once.
 */
@IntegrationTest
class DecisionAtomicityTest {
    @MockitoSpyBean
    private OutboxRepository outboxRepository;

    @Autowired
    private BetPlacementService betPlacementService;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
    }

    private UUID pendingBetWithSaga() {
        UUID raceId = jdbc.queryForObject("SELECT id FROM race WHERE outcome = 'PENDING' LIMIT 1", UUID.class);
        UUID betId = UUID.randomUUID();
        jdbc.update("INSERT INTO bet (id, race_id, customer_id, stake, stake_currency, bet_type, placement_status) "
                    + "VALUES (?, ?, ?, 5.00, 'USD', 'WIN', 'PENDING')", betId, raceId, UUID.randomUUID());
        jdbc.update("INSERT INTO saga (id, type, state, deadline, created_at, updated_at) "
                    + "VALUES (?, 'placement', 'AWAITING_REPLIES', now() + INTERVAL '7 minutes', now(), now())", betId);
        return betId;
    }

    private static BetPlacementEvent reply(UUID betId, Status status) {
        BetPlacementJourney journey = new BetPlacementJourney();
        journey.setEventId(betId);
        journey.setEntityId(betId);
        journey.setStatus(status);
        return new BetPlacementEvent(betId, EventType.INSERT, journey);
    }

    @Test
    void failedDecisionWriteLeavesNothingAndTheRedeliveryDecidesOnce() {
        UUID betId = pendingBetWithSaga();
        UUID decisionId = SagaIds.decisionIdOf(betId);
        // Stub the spy behind the AOP proxy: through the proxy, the stubbing call itself would need a
        // transaction (writeEvent is @TransactionMandatory)
        OutboxRepository spy = AopTestUtils.getUltimateTargetObject(outboxRepository);
        doThrow(new IllegalStateException("outbox down"))
                .when(spy).writeEvent(argThat(e -> e instanceof AbstractJourney j
                                                   && decisionId.equals(j.getEventId())), eq("placement"));

        assertThatThrownBy(() -> betPlacementService.confirmPlacement(reply(betId, Status.APPROVED),
                reply(betId, Status.APPROVED))).hasMessageContaining("outbox down");

        assertThat(jdbc.queryForObject("SELECT state FROM saga WHERE id = ?", String.class, betId))
                .isEqualTo("AWAITING_REPLIES");
        assertThat(jdbc.queryForObject("SELECT placement_status FROM bet WHERE id = ?", String.class, betId))
                .isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE id = ?", Long.class, decisionId)).isZero();

        reset(spy);

        assertThat(betPlacementService.confirmPlacement(reply(betId, Status.APPROVED), reply(betId, Status.APPROVED)))
                .isPresent();
        assertThat(betPlacementService.confirmPlacement(reply(betId, Status.APPROVED), reply(betId, Status.APPROVED)))
                .isEmpty();
        assertThat(jdbc.queryForObject("SELECT placement_status FROM bet WHERE id = ?", String.class, betId))
                .isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE id = ?", Long.class, decisionId)).isOne();
    }
}
