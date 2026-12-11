package se.cloudneutral.betting.wallet;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.http.BetSettlementJourney;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wallet.saga.BettingProcessor;
import se.cloudneutral.betting.wallet.saga.RegistrationProcessor;
import se.cloudneutral.betting.wallet.service.AccountService;
import se.cloudneutral.betting.wallet.service.TransferService;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * The wallet's payout step against the database, called directly (the listener and the changefeed are
 * covered by {@link WalletListenerIdempotencyTest}). A booked payout is confirmed again from the ledger
 * without the accounts being looked up; a rejection isn't recorded, so a later delivery pays once the
 * account exists; and deliveries that both get past the ledger check still book one transaction.
 */
@IntegrationTest
class PayoutReplayTest {
    @MockitoSpyBean
    private AccountService accountService;

    @MockitoSpyBean
    private TransferService transferService;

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
    private void register(UUID customerId) {
        registrationProcessor.createAccounts(registration(customerId));
    }

    /**
     * A freshly deserialized payout request for the bet, as each delivery is.
     */
    private static BetSettlementJourney payout(UUID betId, UUID customerId) {
        BetSettlementJourney settlement = new BetSettlementJourney();
        settlement.setEventId(SagaIds.settlementIdOf(betId));
        settlement.setEntityId(betId);
        settlement.setCustomerId(customerId);
        settlement.setPayout(Money.of("30.00", Money.USD));
        settlement.setStatus(Status.PENDING);
        settlement.setOrigin("betting-wagering");
        return settlement;
    }

    private long transactions(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM transaction WHERE id = ?", Long.class, id);
    }

    private long items(UUID transactionId) {
        return jdbc.queryForObject("SELECT count(*) FROM transaction_item WHERE transaction_id = ?", Long.class,
                transactionId);
    }

    private BigDecimal customerBalance(UUID customerId) {
        return jdbc.queryForObject("SELECT coalesce(sum(balance), 0) FROM account WHERE foreign_id = ?",
                BigDecimal.class, customerId);
    }

    private BigDecimal operatorBalance(UUID customerId) {
        return jdbc.queryForObject("SELECT o.balance FROM account c JOIN account o ON o.id = c.operator_id "
                                   + "WHERE c.foreign_id = ?", BigDecimal.class, customerId);
    }

    private String reply(UUID eventId) {
        return jdbc.queryForObject("SELECT payload::STRING FROM outbox WHERE id = ?", String.class, eventId);
    }

    private String replyStatus(UUID eventId) {
        return jdbc.queryForObject("SELECT payload->>'status' FROM outbox WHERE id = ?", String.class, eventId);
    }

    @Test
    void bookedPayoutIsConfirmedAgainWithoutTheAccountsOrTheBalances() {
        UUID customerId = UUID.randomUUID();
        UUID betId = UUID.randomUUID();
        UUID settlementId = SagaIds.settlementIdOf(betId);
        register(customerId);
        assertThat(bettingProcessor.transferPayout(payout(betId, customerId)).getStatus())
                .isEqualTo(Status.APPROVED);
        BigDecimal operatorAfterPayout = operatorBalance(customerId);
        String firstReply = reply(settlementId);
        AccountService accounts = AopTestUtils.getUltimateTargetObject(accountService);
        clearInvocations(accounts);

        BetSettlementJourney again = bettingProcessor.transferPayout(payout(betId, customerId));

        assertThat(again.getStatus()).isEqualTo(Status.APPROVED);
        // Answered from the ledger: neither account is looked up again
        verify(accounts, never()).findCustomerAccountByForeignId(any());
        verify(accounts, never()).findOperatorAccountById(any());
        assertThat(transactions(settlementId)).isOne();
        assertThat(items(settlementId)).isEqualTo(2);
        assertThat(customerBalance(customerId)).isEqualByComparingTo("280.00"); // 250 + 30, once
        assertThat(operatorBalance(customerId)).isEqualByComparingTo(operatorAfterPayout);
        // The same outbox row, rewritten with the same reply
        assertThat(reply(settlementId)).isEqualTo(firstReply);
    }

    @Test
    void rejectedPayoutIsPaidOnceTheMissingAccountExists() {
        // The account is missing because it isn't created yet: the supported lifecycle never removes one
        UUID customerId = UUID.randomUUID();
        UUID betId = UUID.randomUUID();
        UUID settlementId = SagaIds.settlementIdOf(betId);

        BetSettlementJourney rejected = bettingProcessor.transferPayout(payout(betId, customerId));

        assertThat(rejected.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(rejected.getStatusDetail()).startsWith("No such customer account");
        assertThat(transactions(settlementId)).isZero();
        assertThat(replyStatus(settlementId)).isEqualTo("rejected");

        register(customerId);
        BetSettlementJourney approved = bettingProcessor.transferPayout(payout(betId, customerId));

        // The rejection wasn't recorded: the redelivery is evaluated afresh and pays
        assertThat(approved.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(transactions(settlementId)).isOne();
        assertThat(items(settlementId)).isEqualTo(2);
        assertThat(customerBalance(customerId)).isEqualByComparingTo("280.00");
        assertThat(replyStatus(settlementId)).isEqualTo("approved");
    }

    @Test
    void deliveriesThatBothPassTheLedgerCheckBookOneTransaction() throws Exception {
        UUID customerId = UUID.randomUUID();
        UUID betId = UUID.randomUUID();
        UUID settlementId = SagaIds.settlementIdOf(betId);
        register(customerId);
        BigDecimal operatorBefore = operatorBalance(customerId);

        // Hold the first two lookups until both have found nothing, so both deliveries go on to book:
        // the check-then-insert race the conditional insert must close. A retried attempt (40001)
        // looks again without waiting.
        TransferService transfers = AopTestUtils.getUltimateTargetObject(transferService);
        CyclicBarrier bothChecked = new CyclicBarrier(2);
        AtomicInteger lookups = new AtomicInteger();
        doAnswer(invocation -> {
            Object found = invocation.callRealMethod();
            if (lookups.incrementAndGet() <= 2) {
                bothChecked.await(30, SECONDS);
            }
            return found;
        }).when(transfers).findTransaction(eq(settlementId));

        List<BetSettlementJourney> replies;
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<BetSettlementJourney> first = executor.submit(() -> bettingProcessor.transferPayout(payout(betId, customerId)));
            Future<BetSettlementJourney> second = executor.submit(() -> bettingProcessor.transferPayout(payout(betId, customerId)));
            replies = List.of(first.get(60, SECONDS), second.get(60, SECONDS));
        }

        assertThat(lookups.get()).isGreaterThanOrEqualTo(2);
        assertThat(replies).allSatisfy(reply -> assertThat(reply.getStatus()).isEqualTo(Status.APPROVED));
        assertThat(transactions(settlementId)).isOne();
        assertThat(items(settlementId)).isEqualTo(2);
        assertThat(customerBalance(customerId)).isEqualByComparingTo("280.00");
        assertThat(operatorBalance(customerId)).isEqualByComparingTo(operatorBefore.subtract(new BigDecimal("30.00")));
        assertThat(replyStatus(settlementId)).isEqualTo("approved");
    }
}
