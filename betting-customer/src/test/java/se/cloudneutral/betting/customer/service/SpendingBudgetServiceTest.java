package se.cloudneutral.betting.customer.service;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.test.MutableClock;
import se.cloudneutral.betting.customer.domain.Customer;
import se.cloudneutral.betting.customer.repository.CustomerRepository;
import se.cloudneutral.betting.customer.repository.InMemorySagaStepRepository;
import se.cloudneutral.betting.customer.repository.InMemorySpendingPeriodRepository;
import se.cloudneutral.betting.customer.repository.SagaStep;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
class SpendingBudgetServiceTest {
    private static final UUID CUSTOMER_ID = UUID.randomUUID();

    private static final Jurisdiction JURISDICTION = Jurisdiction.values()[0];

    @Mock
    private CustomerRepository customerRepository;

    @Mock
    private OutboxRepository outboxRepository;

    private final MutableClock clock = MutableClock.startingAt(Instant.parse("2026-01-01T00:00:00Z"));

    private final InMemorySagaStepRepository sagaSteps = new InMemorySagaStepRepository();

    private final InMemorySpendingPeriodRepository spendingPeriods = new InMemorySpendingPeriodRepository();

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    private SpendingBudgetService service;

    @BeforeEach
    void setUp() {
        service = new SpendingBudgetService(customerRepository, sagaSteps, spendingPeriods, outboxRepository,
                meterRegistry, clock, Duration.ofMinutes(1));
    }

    private double ignoredCount() {
        return meterRegistry.counter("saga.step.ignored", "step", SpendingBudgetService.PLACEMENT_STEP).count();
    }

    private void givenCustomer(Status status, String budget) {
        Customer customer = Customer.builder()
                .withId(CUSTOMER_ID)
                .withName("Alice")
                .withJurisdiction(JURISDICTION)
                .withStatus(status)
                .withSpendingBudget(usd(budget))
                .build();
        lenient().when(customerRepository.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
    }

    private static Money usd(String amount) {
        return Money.of(amount, Money.USD);
    }

    private static BetPlacementJourney placement(String stake) {
        BetPlacementJourney placement = new BetPlacementJourney();
        placement.setEventId(UUID.randomUUID());
        placement.setEntityId(placement.getEventId());
        placement.setCustomerId(CUSTOMER_ID);
        placement.setRaceId(UUID.randomUUID());
        placement.setStake(usd(stake));
        placement.setStatus(Status.PENDING);
        placement.setOrigin("betting-wagering");
        return placement;
    }

    private static BetPlacementJourney rollbackOf(BetPlacementJourney original, String origin) {
        BetPlacementJourney rollback = new BetPlacementJourney();
        rollback.setEventId(original.getEventId());
        rollback.setEntityId(original.getEntityId());
        rollback.setCustomerId(original.getCustomerId());
        rollback.setRaceId(original.getRaceId());
        rollback.setStake(original.getStake());
        rollback.setStatus(Status.ROLLBACK);
        rollback.setOrigin(origin);
        return rollback;
    }

    private Status acquire(BetPlacementJourney placement) {
        return service.acquireSpendingCredits(placement).getStatus();
    }

    @Test
    void unknownCustomerIsRejected() {
        when(customerRepository.findById(any())).thenReturn(Optional.empty());

        BetPlacementJourney result = service.acquireSpendingCredits(placement("10.00"));

        assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(result.getOrigin()).isEqualTo("customer-service");
        assertThat(result.getStatusDetail()).startsWith("No such customer");
    }

    @Test
    void customerNotApprovedIsRejected() {
        givenCustomer(Status.PENDING, "100.00");

        BetPlacementJourney result = service.acquireSpendingCredits(placement("10.00"));

        assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(result.getStatusDetail()).contains("not approved");
    }

    @Test
    void approvedWithinBudgetAndEnrichedWithCustomerData() {
        givenCustomer(Status.APPROVED, "100.00");

        BetPlacementJourney result = service.acquireSpendingCredits(placement("100.00"));

        assertThat(result.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(result.getOrigin()).isEqualTo("customer-service");
        assertThat(result.getCustomerName()).isEqualTo("Alice");
        assertThat(result.getJurisdiction()).isEqualTo(JURISDICTION);
    }

    @Test
    void rejectedOnceBudgetIsExhausted() {
        givenCustomer(Status.APPROVED, "100.00");

        assertThat(acquire(placement("60.00"))).isEqualTo(Status.APPROVED);
        assertThat(acquire(placement("40.01"))).isEqualTo(Status.REJECTED);
        assertThat(acquire(placement("40.00"))).isEqualTo(Status.APPROVED);
    }

    @Test
    void stakeAboveTheBudgetIsRejectedWithoutTakingCredits() {
        givenCustomer(Status.APPROVED, "100.00");
        BetPlacementJourney placement = placement("100.01");

        BetPlacementJourney result = service.acquireSpendingCredits(placement);

        assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(result.getStatusDetail()).startsWith("Stake above the spending budget");
        assertThat(acquire(placement("100.00"))).isEqualTo(Status.APPROVED); // the whole budget is still there
    }

    @Test
    void nonPositiveOrForeignCurrencyStakeIsRejected() {
        givenCustomer(Status.APPROVED, "100.00");

        assertThat(acquire(placement("0.00"))).isEqualTo(Status.REJECTED);
        assertThat(acquire(placement("-5.00"))).isEqualTo(Status.REJECTED);
        BetPlacementJourney euro = placement("5.00");
        euro.setStake(Money.of("5.00", "EUR"));
        assertThat(acquire(euro)).isEqualTo(Status.REJECTED);
        assertThat(acquire(placement("100.00"))).isEqualTo(Status.APPROVED);
    }

    private SpendingBudgetService withPeriod(Duration period) {
        return new SpendingBudgetService(customerRepository, sagaSteps, spendingPeriods, outboxRepository,
                meterRegistry, clock, period);
    }

    @Test
    void periodOfOneMillisecondIsAccepted() {
        assertThatCode(() -> withPeriod(Duration.ofMillis(1))).doesNotThrowAnyException();
    }

    @Test
    void periodBelowOneMillisecondIsRejected() {
        // toMillis() would be 0 and every period lookup would divide by zero
        assertThatThrownBy(() -> withPeriod(Duration.ofNanos(999_999)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("app.spending.period");
        assertThatThrownBy(() -> withPeriod(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> withPeriod(Duration.ofMinutes(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void periodOfOneDayIsAccepted() {
        assertThatCode(() -> withPeriod(Duration.ofDays(1))).doesNotThrowAnyException();
    }

    @Test
    void periodLongerThanTheSpendingPeriodRowTtlIsRejected() {
        // A row would expire while its period is still current, handing the customer a fresh budget
        assertThatThrownBy(() -> withPeriod(Duration.ofDays(1).plusMillis(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("app.spending.period")
                .hasMessageContaining("PT24H");
    }

    @Test
    void periodsAreAlignedBucketsOfTheClock() {
        assertThat(service.periodStartOf(Instant.parse("2026-01-01T10:42:59.999Z")))
                .isEqualTo(OffsetDateTime.parse("2026-01-01T10:42:00Z"));
        assertThat(service.periodStartOf(Instant.parse("2026-01-01T10:43:00Z")))
                .isEqualTo(OffsetDateTime.parse("2026-01-01T10:43:00Z"));
    }

    @Test
    void creditsTakenMidPeriodAreRecordedAgainstTheAlignedPeriod() {
        givenCustomer(Status.APPROVED, "100.00");
        clock.advance(Duration.ofSeconds(42));
        BetPlacementJourney placement = placement("60.00");

        acquire(placement);

        assertThat(
                sagaSteps.get(placement.getEventId(), SpendingBudgetService.PLACEMENT_STEP).orElseThrow().periodStart())
                .isEqualTo(OffsetDateTime.parse("2026-01-01T00:00:00Z"));
        clock.advance(Duration.ofSeconds(18)); // next period: the full budget again
        assertThat(acquire(placement("100.00"))).isEqualTo(Status.APPROVED);
    }

    @Test
    void redeliveredPendingPlacementDoesNotTakeCreditsTwice() {
        givenCustomer(Status.APPROVED, "100.00");
        BetPlacementJourney placement = placement("60.00");

        assertThat(acquire(placement)).isEqualTo(Status.APPROVED);
        // At-least-once delivery: the same event again. The step must be idempotent and give the
        // same answer without charging again (charging twice would leave 40 and reject).
        assertThat(acquire(placement(placement))).isEqualTo(Status.APPROVED);
        assertThat(acquire(placement("40.00"))).isEqualTo(Status.APPROVED);
    }

    @Test
    void rollbackCausedByCustomerServiceReleasesNothing() {
        givenCustomer(Status.APPROVED, "100.00");
        assertThat(acquire(placement("100.00"))).isEqualTo(Status.APPROVED);

        BetPlacementJourney rejected = placement("50.00");
        assertThat(acquire(rejected)).isEqualTo(Status.REJECTED);

        // The customer service rejected this bet itself, so it never took credits for it.
        service.releaseSpendingCredits(rollbackOf(rejected, "customer-service"));

        // Budget must still be exhausted: nothing was released.
        assertThat(acquire(placement("50.00"))).isEqualTo(Status.REJECTED);
    }

    @Test
    void rollbackReleasesOnlyThatWagerAndKeepsTheLimit() {
        givenCustomer(Status.APPROVED, "100.00");
        BetPlacementJourney first = placement("30.00");
        assertThat(acquire(first)).isEqualTo(Status.APPROVED);
        assertThat(acquire(placement("50.00"))).isEqualTo(Status.APPROVED); // 20 left

        service.releaseSpendingCredits(rollbackOf(first, "wallet-service")); // 50 left

        // Only that wager's credits come back: the period keeps the other 50 spent
        assertThat(acquire(placement("60.00"))).isEqualTo(Status.REJECTED);
        assertThat(acquire(placement("50.00"))).isEqualTo(Status.APPROVED);
    }

    // --- saga_step cells

    @Test
    void firstRequestRecordsTheStepAndWritesOneReply() {
        givenCustomer(Status.APPROVED, "100.00");
        BetPlacementJourney placement = placement("60.00");

        acquire(placement);

        SagaStep step = sagaSteps.get(placement.getEventId(), SpendingBudgetService.PLACEMENT_STEP).orElseThrow();
        assertThat(step.state()).isEqualTo(SagaStep.State.DONE);
        assertThat(step.outcome()).isEqualTo(Status.APPROVED);
        assertThat(step.amount()).isEqualTo(usd("60.00"));
        assertThat(step.periodStart()).isEqualTo(clock.instant().atOffset(java.time.ZoneOffset.UTC));
        verify(outboxRepository, times(1)).writeEvent(any(), eq("placement"));
    }

    @Test
    void redeliveryReplaysWithoutWritingAnotherReply() {
        givenCustomer(Status.APPROVED, "100.00");
        BetPlacementJourney placement = placement("60.00");
        acquire(placement);

        BetPlacementJourney replayed = service.acquireSpendingCredits(placement(placement));

        assertThat(replayed.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(replayed.getStatusDetail()).startsWith("Replayed");
        verify(outboxRepository, times(1)).writeEvent(any(), eq("placement"));
    }

    @Test
    void rejectedRequestIsRecordedWithoutCredits() {
        givenCustomer(Status.PENDING, "100.00");
        BetPlacementJourney placement = placement("10.00");

        assertThat(acquire(placement)).isEqualTo(Status.REJECTED);

        SagaStep step = sagaSteps.get(placement.getEventId(), SpendingBudgetService.PLACEMENT_STEP).orElseThrow();
        assertThat(step.outcome()).isEqualTo(Status.REJECTED);
        assertThat(step.amount()).isNull();
        verify(outboxRepository, times(1)).writeEvent(any(), eq("placement"));
    }

    @Test
    void rollbackBeforeRequestIsRecordedAndTheLateRequestIgnored() {
        givenCustomer(Status.APPROVED, "100.00");
        BetPlacementJourney placement = placement("60.00");

        service.releaseSpendingCredits(rollbackOf(placement, "wallet-service"));
        BetPlacementJourney late = service.acquireSpendingCredits(placement(placement));

        assertThat(late.getStatusDetail()).isEqualTo("Ignored: already compensated");
        assertThat(sagaSteps.get(placement.getEventId(), SpendingBudgetService.PLACEMENT_STEP).orElseThrow().state())
                .isEqualTo(SagaStep.State.COMPENSATED);
        verify(outboxRepository, never()).writeEvent(any(), any());
        assertThat(ignoredCount()).isEqualTo(1.0);
        assertThat(acquire(placement("100.00"))).isEqualTo(Status.APPROVED); // no credits were taken
    }

    @Test
    void requestAfterCompensationIsIgnored() {
        givenCustomer(Status.APPROVED, "100.00");
        BetPlacementJourney placement = placement("60.00");
        acquire(placement);
        service.releaseSpendingCredits(rollbackOf(placement, "customer-service"));

        service.acquireSpendingCredits(placement(placement)); // PENDING redelivered after its ROLLBACK

        assertThat(ignoredCount()).isEqualTo(1.0);
        assertThat(acquire(placement("100.00"))).isEqualTo(Status.APPROVED); // released once, not taken again
    }

    @Test
    void repeatedRollbackReleasesOnce() {
        givenCustomer(Status.APPROVED, "100.00");
        BetPlacementJourney first = placement("30.00");
        acquire(first);
        assertThat(acquire(placement("70.00"))).isEqualTo(Status.APPROVED); // 0 left

        service.releaseSpendingCredits(rollbackOf(first, "wallet-service"));
        service.releaseSpendingCredits(rollbackOf(first, "wallet-service"));

        assertThat(acquire(placement("30.01"))).isEqualTo(Status.REJECTED);
        assertThat(acquire(placement("30.00"))).isEqualTo(Status.APPROVED);
    }

    @Test
    void rollbackIntoALaterPeriodReleasesNothing() {
        givenCustomer(Status.APPROVED, "100.00");
        BetPlacementJourney first = placement("30.00");
        acquire(first);

        clock.advance(Duration.ofMinutes(1).plusMillis(1)); // the service uses one-minute periods
        assertThat(acquire(placement("50.00"))).isEqualTo(Status.APPROVED); // period 2: 50 left

        service.releaseSpendingCredits(rollbackOf(first, "wallet-service")); // credits were from period 1

        assertThat(acquire(placement("50.01"))).isEqualTo(Status.REJECTED);
        assertThat(acquire(placement("50.00"))).isEqualTo(Status.APPROVED);
    }

    private static BetPlacementJourney placement(BetPlacementJourney original) {
        BetPlacementJourney copy = placement(original.getStake().getAmount().toPlainString());
        copy.setEventId(original.getEventId());
        copy.setEntityId(original.getEntityId());
        copy.setRaceId(original.getRaceId());
        return copy;
    }
}
