package se.cloudneutral.betting.wallet;

import java.math.BigDecimal;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

import se.cloudneutral.betting.api.http.AbstractJourney;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.BetSettlementJourney;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wallet.saga.BettingProcessor;
import se.cloudneutral.betting.wallet.saga.RegistrationProcessor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/**
 * A failure after a wallet step has booked its transfer but before its outbox reply is written: the
 * transaction, its items, both balances, the saga_step outcome and the reply roll back together, and
 * the redelivery books exactly one transfer. The failure is injected into the reply write, which runs
 * in the step's transaction after the step method has returned (OutboxAspect).
 */
@IntegrationTest
class FinancialOutboxAtomicityTest {
    @MockitoSpyBean
    private OutboxRepository outboxRepository;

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

    /**
     * Fails the outbox write of this event's reply, as if the reply write (or the commit) failed after
     * the transfer was booked.
     */
    private OutboxRepository failReplyOf(UUID eventId, String aggregateType) {
        // Stub the spy behind the AOP proxy (writeEvent is @TransactionMandatory)
        OutboxRepository spy = AopTestUtils.getUltimateTargetObject(outboxRepository);
        doThrow(new IllegalStateException("outbox down"))
                .when(spy).writeEvent(argThat(e -> e instanceof AbstractJourney j && eventId.equals(j.getEventId())),
                        eq(aggregateType));
        return spy;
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

    private static BetPlacementJourney wager(UUID betId, UUID customerId) {
        BetPlacementJourney placement = new BetPlacementJourney();
        placement.setEventId(betId);
        placement.setEntityId(betId);
        placement.setCustomerId(customerId);
        placement.setStake(Money.of("20.00", Money.USD));
        placement.setStatus(Status.PENDING);
        placement.setOrigin("betting-wagering");
        return placement;
    }

    private static BetSettlementJourney payout(UUID settlementId, UUID betId, UUID customerId) {
        BetSettlementJourney settlement = new BetSettlementJourney();
        settlement.setEventId(settlementId);
        settlement.setEntityId(betId);
        settlement.setCustomerId(customerId);
        settlement.setPayout(Money.of("45.00", Money.USD));
        settlement.setStatus(Status.PENDING);
        return settlement;
    }

    private UUID customer() {
        UUID customerId = UUID.randomUUID();
        registrationProcessor.createAccounts(registration(customerId));
        return customerId;
    }

    private BigDecimal customerBalance(UUID customerId) {
        return jdbc.queryForObject("SELECT coalesce(sum(balance), 0) FROM account WHERE foreign_id = ?",
                BigDecimal.class, customerId);
    }

    private BigDecimal operatorBalance(UUID customerId) {
        return jdbc.queryForObject("SELECT o.balance FROM account c JOIN account o ON o.id = c.operator_id "
                                   + "WHERE c.foreign_id = ?", BigDecimal.class, customerId);
    }

    private long count(String sql, UUID id) {
        return jdbc.queryForObject(sql, Long.class, id);
    }

    private long transactions(UUID id) {
        return count("SELECT count(*) FROM transaction WHERE id = ?", id);
    }

    private long items(UUID id) {
        return count("SELECT count(*) FROM transaction_item WHERE transaction_id = ?", id);
    }

    private long sagaSteps(UUID sagaId) {
        return count("SELECT count(*) FROM saga_step WHERE saga_id = ?", sagaId);
    }

    private long replies(UUID eventId) {
        return count("SELECT count(*) FROM outbox WHERE id = ?", eventId);
    }

    @Test
    void failedWagerReplyLeavesNothingAndTheRedeliveryBooksOnce() {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        BigDecimal operatorBefore = operatorBalance(customerId);
        OutboxRepository spy = failReplyOf(betId, "placement");

        assertThatThrownBy(() -> bettingProcessor.placeWager(wager(betId, customerId)))
                .hasMessageContaining("outbox down");

        assertThat(transactions(betId)).isZero();
        assertThat(items(betId)).isZero();
        assertThat(customerBalance(customerId)).isEqualByComparingTo("250.00");
        assertThat(operatorBalance(customerId)).isEqualByComparingTo(operatorBefore);
        assertThat(sagaSteps(betId)).isZero();
        assertThat(replies(betId)).isZero();

        reset(spy);

        assertThat(bettingProcessor.placeWager(wager(betId, customerId)).getStatus()).isEqualTo(Status.APPROVED);
        assertThat(bettingProcessor.placeWager(wager(betId, customerId)).getStatus()).isEqualTo(Status.APPROVED);
        assertThat(transactions(betId)).isOne();
        assertThat(items(betId)).isEqualTo(2);
        assertThat(customerBalance(customerId)).isEqualByComparingTo("230.00");
        assertThat(operatorBalance(customerId)).isEqualByComparingTo(operatorBefore.add(new BigDecimal("20.00")));
        assertThat(jdbc.queryForObject("SELECT outcome FROM saga_step WHERE saga_id = ?", String.class, betId))
                .isEqualTo("APPROVED");
        assertThat(replies(betId)).isOne();
    }

    @Test
    void failedRegistrationReplyLeavesNothingAndTheRedeliveryBooksOnce() {
        UUID customerId = UUID.randomUUID();
        OutboxRepository spy = failReplyOf(customerId, "registration");

        assertThatThrownBy(() -> registrationProcessor.createAccounts(registration(customerId)))
                .hasMessageContaining("outbox down");

        assertThat(transactions(customerId)).isZero();
        assertThat(items(customerId)).isZero();
        assertThat(count("SELECT count(*) FROM account WHERE foreign_id = ?", customerId)).isZero();
        assertThat(sagaSteps(customerId)).isZero();
        assertThat(replies(customerId)).isZero();

        reset(spy);

        assertThat(registrationProcessor.createAccounts(registration(customerId)).getStatus())
                .isEqualTo(Status.APPROVED);
        assertThat(registrationProcessor.createAccounts(registration(customerId)).getStatus())
                .isEqualTo(Status.APPROVED);
        assertThat(transactions(customerId)).isOne();
        assertThat(items(customerId)).isEqualTo(2);
        assertThat(customerBalance(customerId)).isEqualByComparingTo("250.00");
        assertThat(jdbc.queryForObject("SELECT outcome FROM saga_step WHERE saga_id = ?", String.class, customerId))
                .isEqualTo("APPROVED");
        assertThat(replies(customerId)).isOne();
    }

    @Test
    void failedPayoutReplyLeavesNothingAndTheRedeliveryPaysOnce() {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        UUID settlementId = UUID.randomUUID();
        BigDecimal operatorBefore = operatorBalance(customerId);
        OutboxRepository spy = failReplyOf(settlementId, "settlement");

        assertThatThrownBy(() -> bettingProcessor.transferPayout(payout(settlementId, betId, customerId)))
                .hasMessageContaining("outbox down");

        assertThat(transactions(settlementId)).isZero();
        assertThat(items(settlementId)).isZero();
        assertThat(customerBalance(customerId)).isEqualByComparingTo("250.00");
        assertThat(operatorBalance(customerId)).isEqualByComparingTo(operatorBefore);
        assertThat(replies(settlementId)).isZero();

        reset(spy);

        assertThat(bettingProcessor.transferPayout(payout(settlementId, betId, customerId)).getStatus())
                .isEqualTo(Status.APPROVED);
        assertThat(bettingProcessor.transferPayout(payout(settlementId, betId, customerId)).getStatus())
                .isEqualTo(Status.APPROVED);
        assertThat(transactions(settlementId)).isOne();
        assertThat(items(settlementId)).isEqualTo(2);
        assertThat(customerBalance(customerId)).isEqualByComparingTo("295.00");
        assertThat(operatorBalance(customerId)).isEqualByComparingTo(operatorBefore.subtract(new BigDecimal("45.00")));
        assertThat(replies(settlementId)).isOne();
    }
}
