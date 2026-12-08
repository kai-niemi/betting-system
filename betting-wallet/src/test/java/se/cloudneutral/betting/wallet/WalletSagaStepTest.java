package se.cloudneutral.betting.wallet;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wallet.domain.CustomerAccount;
import se.cloudneutral.betting.wallet.saga.BettingProcessor;
import se.cloudneutral.betting.wallet.saga.RegistrationProcessor;
import se.cloudneutral.betting.wallet.service.AccountService;
import se.cloudneutral.betting.wallet.service.TransferIds;
import se.cloudneutral.betting.wallet.service.TransferRequest;
import se.cloudneutral.betting.wallet.service.TransferService;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The wallet's own record of its saga steps: a redelivered request gets the recorded outcome
 * without its funds being checked again, and a request arriving after its compensation is ignored.
 * The processors are called directly, in delivery order.
 */
@IntegrationTest
class WalletSagaStepTest {
    @Autowired
    private RegistrationProcessor registrationProcessor;

    @Autowired
    private BettingProcessor bettingProcessor;

    @Autowired
    private AccountService accountService;

    @Autowired
    private TransferService transferService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
    }

    private static RegistrationJourney registration(UUID customerId, Status status) {
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEventId(customerId);
        journey.setEntityId(customerId);
        journey.setName("customer-" + customerId);
        journey.setJurisdiction(Jurisdiction.SE);
        journey.setStatus(status);
        return journey;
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

    /**
     * A customer with the 250.00 welcome bonus.
     */
    private UUID customer() {
        UUID customerId = UUID.randomUUID();
        registrationProcessor.createAccounts(registration(customerId, Status.PENDING));
        return customerId;
    }

    /**
     * Funds from the customer's operator, as a balanced transfer (the ledger stays at zero).
     */
    private void deposit(UUID customerId, String amount) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            CustomerAccount account = accountService.findCustomerAccountByForeignId(customerId).orElseThrow();
            transferService.submitTransferRequest(TransferRequest.builder()
                    .withId(UUID.randomUUID())
                    .withJurisdiction(account.getJurisdiction())
                    .withTransactionType("test-deposit")
                    .withBookingDate(LocalDate.now())
                    .withTransferDate(LocalDate.now())
                    .addLeg().withId(account.getId()).withAmount(Money.of(amount, Money.USD)).withNote("deposit").then()
                    .addLeg().withId(account.getOperatorId()).withAmount(Money.of(amount, Money.USD).negate())
                    .withNote("deposit").then()
                    .build());
        });
    }

    private BigDecimal balanceOf(UUID customerId) {
        return jdbc.queryForObject("SELECT coalesce(sum(balance), 0) FROM account WHERE foreign_id = ?",
                BigDecimal.class, customerId);
    }

    private long transactions(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM transaction WHERE id = ?", Long.class, id);
    }

    @Test
    void wagerRedeliveredAfterTheBalanceDroppedReplaysItsApproval() {
        // The whole balance is staked: re-checking funds on the redelivery would now reject it
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();

        BetPlacementJourney first = bettingProcessor.placeWager(placement(betId, customerId, "250.00", Status.PENDING));
        BetPlacementJourney redelivered = bettingProcessor.placeWager(
                placement(betId, customerId, "250.00", Status.PENDING));

        assertThat(first.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(redelivered.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(transactions(betId)).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("0.00");
    }

    @Test
    void wagerRedeliveredAfterARejectionReplaysTheRejection() {
        // Rejected for insufficient funds; the redelivery must not book it once funds are there
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();

        BetPlacementJourney first = bettingProcessor.placeWager(placement(betId, customerId, "280.00", Status.PENDING));
        deposit(customerId, "100.00");
        BetPlacementJourney redelivered = bettingProcessor.placeWager(
                placement(betId, customerId, "280.00", Status.PENDING));

        assertThat(first.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(redelivered.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(transactions(betId)).isZero();
    }

    @Test
    void wagerArrivingAfterItsRollbackIsIgnored() {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();

        bettingProcessor.cancelWager(placement(betId, customerId, "5.00", Status.ROLLBACK));
        BetPlacementJourney late = bettingProcessor.placeWager(placement(betId, customerId, "5.00", Status.PENDING));

        assertThat(late.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(transactions(betId)).isZero();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("250.00");
    }

    @Test
    void wagerRolledBackTwiceIsReversedOnce() {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        bettingProcessor.placeWager(placement(betId, customerId, "5.00", Status.PENDING));

        bettingProcessor.cancelWager(placement(betId, customerId, "5.00", Status.ROLLBACK));
        bettingProcessor.cancelWager(placement(betId, customerId, "5.00", Status.ROLLBACK));

        assertThat(transactions(TransferIds.reversalOf(betId))).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("250.00");
    }

    @Test
    void registrationArrivingAfterItsRollbackIsIgnored() {
        UUID customerId = UUID.randomUUID();

        registrationProcessor.reverseAccounts(registration(customerId, Status.ROLLBACK));
        RegistrationJourney late = registrationProcessor.createAccounts(registration(customerId, Status.PENDING));

        assertThat(late.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(transactions(customerId)).isZero(); // no welcome bonus
        assertThat(balanceOf(customerId)).isEqualByComparingTo("0.00");
    }

    @Test
    void registrationRedeliveredReplaysItsApprovalWithTheOperator() {
        UUID customerId = UUID.randomUUID();

        RegistrationJourney first = registrationProcessor.createAccounts(registration(customerId, Status.PENDING));
        RegistrationJourney redelivered = registrationProcessor.createAccounts(
                registration(customerId, Status.PENDING));

        assertThat(redelivered.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(redelivered.getOperatorId()).isEqualTo(first.getOperatorId());
        assertThat(transactions(customerId)).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("250.00");
    }

    @Test
    void rejectedWagerRedeliveredLongAfterwardsStaysRejected() {
        // A REJECTED row never expires: age it past any fixed TTL, add funds, redeliver
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        bettingProcessor.placeWager(placement(betId, customerId, "280.00", Status.PENDING));
        jdbc.update("UPDATE saga_step SET updated_at = now() - INTERVAL '30 days' WHERE saga_id = ?", betId);
        deposit(customerId, "100.00");

        BetPlacementJourney redelivered = bettingProcessor.placeWager(
                placement(betId, customerId, "280.00", Status.PENDING));

        assertThat(redelivered.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(transactions(betId)).isZero();
    }

    @Test
    void wagerRedeliveredAfterItsApprovedRowExpiredStillRepliesApprovedFromTheLedger() {
        // The APPROVED row expires (simulated by deleting it); the booked transaction decides,
        // before any funds check: the balance is 0.00 now, so a funds check would reject
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        bettingProcessor.placeWager(placement(betId, customerId, "250.00", Status.PENDING));
        jdbc.update("DELETE FROM saga_step WHERE saga_id = ?", betId);

        BetPlacementJourney redelivered = bettingProcessor.placeWager(
                placement(betId, customerId, "250.00", Status.PENDING));

        assertThat(redelivered.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(transactions(betId)).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("0.00");
        assertThat(jdbc.queryForObject("SELECT outcome FROM saga_step WHERE saga_id = ? AND step = 'placement.wager'",
                String.class, betId)).isEqualTo("APPROVED");
    }

    @Test
    void rollbackAfterItsApprovedRowExpiredStillReversesTheWager() {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        bettingProcessor.placeWager(placement(betId, customerId, "5.00", Status.PENDING));
        jdbc.update("DELETE FROM saga_step WHERE saga_id = ?", betId);

        bettingProcessor.cancelWager(placement(betId, customerId, "5.00", Status.ROLLBACK));

        assertThat(transactions(TransferIds.reversalOf(betId))).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("250.00");
    }

    @Test
    void registrationRedeliveredAfterItsApprovedRowExpiredRepliesApprovedFromTheLedger() {
        UUID customerId = UUID.randomUUID();
        RegistrationJourney first = registrationProcessor.createAccounts(registration(customerId, Status.PENDING));
        jdbc.update("DELETE FROM saga_step WHERE saga_id = ?", customerId);

        RegistrationJourney redelivered = registrationProcessor.createAccounts(
                registration(customerId, Status.PENDING));

        assertThat(redelivered.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(redelivered.getOperatorId()).isEqualTo(first.getOperatorId());
        assertThat(transactions(customerId)).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("250.00");
    }

    @Test
    void compensationSetsUpdatedAt() {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        bettingProcessor.placeWager(placement(betId, customerId, "5.00", Status.PENDING));
        jdbc.update("UPDATE saga_step SET updated_at = now() - INTERVAL '1 day' WHERE saga_id = ?", betId);

        bettingProcessor.cancelWager(placement(betId, customerId, "5.00", Status.ROLLBACK));

        assertThat(jdbc.queryForObject("SELECT state = 'COMPENSATED' AND updated_at > now() - INTERVAL '1 minute' "
                                       + "FROM saga_step WHERE saga_id = ?", Boolean.class, betId)).isTrue();
    }
}
