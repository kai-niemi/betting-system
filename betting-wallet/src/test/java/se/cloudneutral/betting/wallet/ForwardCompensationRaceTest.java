package se.cloudneutral.betting.wallet;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wallet.repository.SagaStepRepository;
import se.cloudneutral.betting.wallet.saga.BettingProcessor;
import se.cloudneutral.betting.wallet.saga.RegistrationProcessor;
import se.cloudneutral.betting.wallet.service.TransferIds;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

/**
 * A participant's forward step and its compensation running at the same time, for the wallet's
 * registration and placement steps. The winner is paused inside its transaction right after it has
 * written its {@code saga_step} row; the other is shown to wait on that row, then the winner is let go.
 * {@link WalletSagaStepTest} covers the same orders one after the other.
 */
@IntegrationTest
class ForwardCompensationRaceTest {
    @MockitoSpyBean
    private SagaStepRepository sagaStepRepository;

    @Autowired
    private RegistrationProcessor registrationProcessor;

    @Autowired
    private BettingProcessor bettingProcessor;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;

    private final CountDownLatch paused = new CountDownLatch(1);

    private final CountDownLatch resume = new CountDownLatch(1);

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

    private static BetPlacementJourney placement(UUID betId, UUID customerId, Status status) {
        BetPlacementJourney placement = new BetPlacementJourney();
        placement.setEventId(betId);
        placement.setEntityId(betId);
        placement.setCustomerId(customerId);
        placement.setStake(Money.of("20.00", Money.USD));
        placement.setStatus(status);
        placement.setOrigin("betting-wagering");
        return placement;
    }

    /**
     * A customer with the 250.00 welcome bonus (registered before any pause is stubbed).
     */
    private UUID customer() {
        UUID customerId = UUID.randomUUID();
        registrationProcessor.createAccounts(registration(customerId, Status.PENDING));
        return customerId;
    }

    /**
     * Pauses the forward step of this saga after its claim, inside its transaction.
     */
    private void pauseForwardAfterClaim(UUID sagaId, String step) {
        SagaStepRepository spy = AopTestUtils.getUltimateTargetObject(sagaStepRepository);
        doAnswer(invocation -> {
            Object claimed = invocation.callRealMethod();
            paused.countDown();
            assertThat(resume.await(30, SECONDS)).isTrue();
            return claimed;
        }).when(spy).claim(eq(sagaId), eq(step));
    }

    /**
     * Pauses the compensation of this saga after it has recorded COMPENSATED, inside its transaction.
     */
    private void pauseCompensationAfterInsert(UUID sagaId, String step) {
        SagaStepRepository spy = AopTestUtils.getUltimateTargetObject(sagaStepRepository);
        doAnswer(invocation -> {
            Object inserted = invocation.callRealMethod();
            paused.countDown();
            assertThat(resume.await(30, SECONDS)).isTrue();
            return inserted;
        }).when(spy).insertCompensated(eq(sagaId), eq(step));
    }

    /**
     * Runs the winner until it pauses, starts the loser, shows that the loser waits on the winner's
     * saga_step row, then lets both finish.
     */
    private <W, L> void race(Callable<W> winner, Callable<L> loser, Map<String, Object> results) throws Exception {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Future<W> first = executor.submit(winner);
                assertThat(paused.await(30, SECONDS)).isTrue();

                Future<L> second = executor.submit(loser);
                await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(2)).until(() -> !second.isDone());

                resume.countDown();
                results.put("winner", first.get(30, SECONDS));
                results.put("loser", second.get(30, SECONDS));
            } finally {
                resume.countDown();
            }
        }
    }

    private BigDecimal balanceOf(UUID customerId) {
        return jdbc.queryForObject("SELECT coalesce(sum(balance), 0) FROM account WHERE foreign_id = ?",
                BigDecimal.class, customerId);
    }

    private long transactions(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM transaction WHERE id = ?", Long.class, id);
    }

    private Map<String, Object> sagaStep(UUID sagaId, String step) {
        return jdbc.queryForMap("SELECT state, outcome FROM saga_step WHERE saga_id = ? AND step = ?", sagaId, step);
    }

    private String replyStatus(UUID eventId) {
        return jdbc.queryForObject("SELECT payload->>'status' FROM outbox WHERE id = ?", String.class, eventId);
    }

    @Test
    void wagerWinningTheRaceIsReversedByItsConcurrentRollback() throws Exception {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        pauseForwardAfterClaim(betId, BettingProcessor.WAGER_STEP);

        Map<String, Object> results = new HashMap<>();
        race(() -> bettingProcessor.placeWager(placement(betId, customerId, Status.PENDING)),
                () -> bettingProcessor.cancelWager(placement(betId, customerId, Status.ROLLBACK)),
                results);

        assertThat(((BetPlacementJourney) results.get("winner")).getStatus()).isEqualTo(Status.APPROVED);
        assertThat(((BetPlacementJourney) results.get("loser")).getStatusDetail()).isEqualTo("Bet wager reversed");
        assertThat(transactions(betId)).isOne();
        assertThat(transactions(TransferIds.reversalOf(betId))).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("250.00");
        assertThat(sagaStep(betId, BettingProcessor.WAGER_STEP))
                .containsEntry("state", "COMPENSATED").containsEntry("outcome", "APPROVED");
        assertThat(replyStatus(betId)).isEqualTo("approved");

        // Compensation repeated: reversed once; the request repeated: ignored, nothing booked
        bettingProcessor.cancelWager(placement(betId, customerId, Status.ROLLBACK));
        assertThat(bettingProcessor.placeWager(placement(betId, customerId, Status.PENDING)).getStatus())
                .isEqualTo(Status.REJECTED);
        assertThat(transactions(betId)).isOne();
        assertThat(transactions(TransferIds.reversalOf(betId))).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("250.00");
    }

    @Test
    void rollbackWinningTheRaceKeepsItsConcurrentWagerFromBooking() throws Exception {
        UUID customerId = customer();
        UUID betId = UUID.randomUUID();
        pauseCompensationAfterInsert(betId, BettingProcessor.WAGER_STEP);

        Map<String, Object> results = new HashMap<>();
        race(() -> bettingProcessor.cancelWager(placement(betId, customerId, Status.ROLLBACK)),
                () -> bettingProcessor.placeWager(placement(betId, customerId, Status.PENDING)),
                results);

        BetPlacementJourney wager = (BetPlacementJourney) results.get("loser");
        assertThat(wager.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(wager.getStatusDetail()).isEqualTo("Ignored: already compensated");
        assertThat(((BetPlacementJourney) results.get("winner")).getStatusDetail())
                .isEqualTo("Bet wager not reversed (no wager booked)");
        assertThat(transactions(betId)).isZero();
        assertThat(transactions(TransferIds.reversalOf(betId))).isZero();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("250.00");
        Map<String, Object> step = sagaStep(betId, BettingProcessor.WAGER_STEP);
        assertThat(step).containsEntry("state", "COMPENSATED");
        assertThat(step.get("outcome")).isNull();
        assertThat(replyStatus(betId)).isEqualTo("rejected");

        bettingProcessor.cancelWager(placement(betId, customerId, Status.ROLLBACK));
        bettingProcessor.placeWager(placement(betId, customerId, Status.PENDING));
        assertThat(transactions(betId)).isZero();
        assertThat(transactions(TransferIds.reversalOf(betId))).isZero();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("250.00");
    }

    @Test
    void registrationWinningTheRaceIsReversedByItsConcurrentRollback() throws Exception {
        UUID customerId = UUID.randomUUID();
        pauseForwardAfterClaim(customerId, RegistrationProcessor.ACCOUNTS_STEP);

        Map<String, Object> results = new HashMap<>();
        race(() -> registrationProcessor.createAccounts(registration(customerId, Status.PENDING)),
                () -> {
                    registrationProcessor.reverseAccounts(registration(customerId, Status.ROLLBACK));
                    return "reversed";
                },
                results);

        assertThat(((RegistrationJourney) results.get("winner")).getStatus()).isEqualTo(Status.APPROVED);
        assertThat(transactions(customerId)).isOne();
        assertThat(transactions(TransferIds.reversalOf(customerId))).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("0.00");
        assertThat(sagaStep(customerId, RegistrationProcessor.ACCOUNTS_STEP))
                .containsEntry("state", "COMPENSATED").containsEntry("outcome", "APPROVED");
        assertThat(replyStatus(customerId)).isEqualTo("approved");

        registrationProcessor.reverseAccounts(registration(customerId, Status.ROLLBACK));
        assertThat(registrationProcessor.createAccounts(registration(customerId, Status.PENDING)).getStatus())
                .isEqualTo(Status.REJECTED);
        assertThat(transactions(customerId)).isOne();
        assertThat(transactions(TransferIds.reversalOf(customerId))).isOne();
        assertThat(balanceOf(customerId)).isEqualByComparingTo("0.00");
    }

    @Test
    void rollbackWinningTheRaceKeepsItsConcurrentRegistrationFromBooking() throws Exception {
        UUID customerId = UUID.randomUUID();
        pauseCompensationAfterInsert(customerId, RegistrationProcessor.ACCOUNTS_STEP);

        Map<String, Object> results = new HashMap<>();
        race(() -> {
                    registrationProcessor.reverseAccounts(registration(customerId, Status.ROLLBACK));
                    return "reversed";
                },
                () -> registrationProcessor.createAccounts(registration(customerId, Status.PENDING)),
                results);

        RegistrationJourney registration = (RegistrationJourney) results.get("loser");
        assertThat(registration.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(registration.getStatusDetail()).isEqualTo("Ignored: already compensated");
        assertThat(transactions(customerId)).isZero();
        assertThat(transactions(TransferIds.reversalOf(customerId))).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM account WHERE foreign_id = ?", Long.class, customerId))
                .isZero();
        Map<String, Object> step = sagaStep(customerId, RegistrationProcessor.ACCOUNTS_STEP);
        assertThat(step).containsEntry("state", "COMPENSATED");
        assertThat(step.get("outcome")).isNull();
        assertThat(replyStatus(customerId)).isEqualTo("rejected");

        registrationProcessor.reverseAccounts(registration(customerId, Status.ROLLBACK));
        registrationProcessor.createAccounts(registration(customerId, Status.PENDING));
        assertThat(transactions(customerId)).isZero();
        assertThat(transactions(TransferIds.reversalOf(customerId))).isZero();
    }
}
