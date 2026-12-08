package se.cloudneutral.betting.customer;

import java.math.BigDecimal;
import java.time.Duration;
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
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.customer.repository.SagaStepRepository;
import se.cloudneutral.betting.customer.service.SpendingBudgetService;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

/**
 * The customer service's spending step and its compensation running at the same time. The winner is
 * paused inside its transaction right after it has written its {@code saga_step} row; the other is
 * shown to wait on that row, then the winner is let go. Another placement has already taken 30.00 of
 * the budget, so a release applied twice would show. {@code SpendingBudgetServiceTest} covers the same
 * orders one after the other.
 */
@IntegrationTest
class SpendingCompensationRaceTest {
    private static final String STEP = SpendingBudgetService.PLACEMENT_STEP;

    @MockitoSpyBean
    private SagaStepRepository sagaStepRepository;

    @Autowired
    private SpendingBudgetService spendingBudgetService;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;

    private final CountDownLatch paused = new CountDownLatch(1);

    private final CountDownLatch resume = new CountDownLatch(1);

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
    }

    /**
     * An approved customer with a 100.00 budget, of which another placement has taken 30.00.
     */
    private UUID customerWithCreditsTaken() {
        UUID customerId = UUID.randomUUID();
        jdbc.update("INSERT INTO customer (id, email, name, jurisdiction, status, spending_budget_amount, "
                    + "spending_budget_currency) VALUES (?, ?, 'Ada', 'SE', 'APPROVED', 100.00, 'USD')",
                customerId, "ada-" + customerId + "@betting.com");
        assertThat(spendingBudgetService.acquireSpendingCredits(
                placement(UUID.randomUUID(), customerId, "30.00", Status.PENDING)).getStatus())
                .isEqualTo(Status.APPROVED);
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

    private void pauseForwardAfterClaim(UUID betId) {
        SagaStepRepository spy = AopTestUtils.getUltimateTargetObject(sagaStepRepository);
        doAnswer(invocation -> {
            Object claimed = invocation.callRealMethod();
            paused.countDown();
            assertThat(resume.await(30, SECONDS)).isTrue();
            return claimed;
        }).when(spy).claim(eq(betId), eq(STEP));
    }

    private void pauseCompensationAfterInsert(UUID betId) {
        SagaStepRepository spy = AopTestUtils.getUltimateTargetObject(sagaStepRepository);
        doAnswer(invocation -> {
            Object inserted = invocation.callRealMethod();
            paused.countDown();
            assertThat(resume.await(30, SECONDS)).isTrue();
            return inserted;
        }).when(spy).insertCompensated(eq(betId), eq(STEP));
    }

    /**
     * Runs the winner until it pauses, starts the loser, shows that the loser waits on the winner's
     * saga_step row, then lets both finish. Returns the loser's result.
     */
    private <L> L race(Callable<?> winner, Callable<L> loser) throws Exception {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Future<?> first = executor.submit(winner);
                assertThat(paused.await(30, SECONDS)).isTrue();

                Future<L> second = executor.submit(loser);
                await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(2)).until(() -> !second.isDone());

                resume.countDown();
                first.get(30, SECONDS);
                return second.get(30, SECONDS);
            } finally {
                resume.countDown();
            }
        }
    }

    private BigDecimal spent(UUID customerId) {
        return jdbc.queryForObject("SELECT coalesce(sum(spent), 0) FROM spending_period WHERE customer_id = ?",
                BigDecimal.class, customerId);
    }

    private Map<String, Object> sagaStep(UUID betId) {
        return jdbc.queryForMap("SELECT state, outcome, amount FROM saga_step WHERE saga_id = ? AND step = ?",
                betId, STEP);
    }

    private long replies(UUID betId) {
        return jdbc.queryForObject("SELECT count(*) FROM outbox WHERE id = ?", Long.class, betId);
    }

    @Test
    void creditsTakenByTheWinningRequestAreReleasedByItsConcurrentRollback() throws Exception {
        UUID customerId = customerWithCreditsTaken();
        UUID betId = UUID.randomUUID();
        pauseForwardAfterClaim(betId);

        race(() -> spendingBudgetService.acquireSpendingCredits(placement(betId, customerId, "20.00", Status.PENDING)),
                () -> {
                    spendingBudgetService.releaseSpendingCredits(
                            placement(betId, customerId, "20.00", Status.ROLLBACK));
                    return "released";
                });

        assertThat(spent(customerId)).isEqualByComparingTo("30.00");
        Map<String, Object> step = sagaStep(betId);
        assertThat(step).containsEntry("state", "COMPENSATED").containsEntry("outcome", "APPROVED");
        assertThat((BigDecimal) step.get("amount")).isEqualByComparingTo("20.00");
        assertThat(jdbc.queryForObject("SELECT payload->>'status' FROM outbox WHERE id = ?", String.class, betId))
                .isEqualTo("approved");

        // Compensation repeated: released once; the request repeated: ignored, nothing taken
        spendingBudgetService.releaseSpendingCredits(placement(betId, customerId, "20.00", Status.ROLLBACK));
        assertThat(spendingBudgetService.acquireSpendingCredits(placement(betId, customerId, "20.00", Status.PENDING))
                .getStatus()).isEqualTo(Status.REJECTED);
        assertThat(spent(customerId)).isEqualByComparingTo("30.00");
        assertThat(replies(betId)).isOne();
    }

    @Test
    void rollbackWinningTheRaceKeepsItsConcurrentRequestFromTakingCredits() throws Exception {
        UUID customerId = customerWithCreditsTaken();
        UUID betId = UUID.randomUUID();
        pauseCompensationAfterInsert(betId);

        BetPlacementJourney request = race(
                () -> {
                    spendingBudgetService.releaseSpendingCredits(
                            placement(betId, customerId, "20.00", Status.ROLLBACK));
                    return "released";
                },
                () -> spendingBudgetService.acquireSpendingCredits(
                        placement(betId, customerId, "20.00", Status.PENDING)));

        assertThat(request.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(request.getStatusDetail()).isEqualTo("Ignored: already compensated");
        assertThat(spent(customerId)).isEqualByComparingTo("30.00");
        Map<String, Object> step = sagaStep(betId);
        assertThat(step).containsEntry("state", "COMPENSATED");
        assertThat(step.get("outcome")).isNull();
        assertThat(step.get("amount")).isNull();
        assertThat(replies(betId)).as("an ignored request writes no reply").isZero();

        spendingBudgetService.releaseSpendingCredits(placement(betId, customerId, "20.00", Status.ROLLBACK));
        spendingBudgetService.acquireSpendingCredits(placement(betId, customerId, "20.00", Status.PENDING));
        assertThat(spent(customerId)).isEqualByComparingTo("30.00");
        assertThat(replies(betId)).isZero();
    }
}
