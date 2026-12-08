package se.cloudneutral.betting.customer.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.customer.domain.Customer;
import se.cloudneutral.betting.customer.repository.CustomerRepository;
import se.cloudneutral.betting.customer.repository.SagaStep;
import se.cloudneutral.betting.customer.repository.SagaStepRepository;
import se.cloudneutral.betting.customer.repository.SpendingPeriodRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * The customer service's step in the placement journey: spending credits per customer and period,
 * kept in the customer database ({@code spending_period}), so every instance sees the same budget
 * and a restart changes nothing. Periods are aligned buckets of the configured length, computed from
 * the service clock.
 */
@Service
public class SpendingBudgetService {
    /**
     * The saga step this service performs in the placement journey (key in {@code saga_step}).
     */
    public static final String PLACEMENT_STEP = "placement.spending";

    /**
     * Shortest spending period: periods are computed in whole milliseconds.
     */
    static final Duration MIN_PERIOD = Duration.ofMillis(1);

    /**
     * Longest spending period: the {@code spending_period} row TTL (V1__baseline.sql). A longer period
     * would let a row expire while its period is still current and hand the customer a fresh budget.
     */
    static final Duration MAX_PERIOD = Duration.ofDays(1);

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final CustomerRepository customerRepository;

    private final SagaStepRepository sagaStepRepository;

    private final SpendingPeriodRepository spendingPeriodRepository;

    private final OutboxRepository outboxRepository;

    private final Clock clock;

    private final Duration period;

    private final Counter ignoredAfterCompensation;

    public SpendingBudgetService(CustomerRepository customerRepository,
                                 SagaStepRepository sagaStepRepository,
                                 SpendingPeriodRepository spendingPeriodRepository,
                                 OutboxRepository outboxRepository,
                                 MeterRegistry meterRegistry,
                                 Clock clock,
                                 @Value("${app.spending.period:PT1M}") Duration period) {
        if (period.compareTo(MIN_PERIOD) < 0 || period.compareTo(MAX_PERIOD) > 0) {
            throw new IllegalArgumentException("app.spending.period must be between " + MIN_PERIOD + " and "
                                               + MAX_PERIOD + " (the spending_period row TTL), was " + period);
        }
        this.customerRepository = customerRepository;
        this.sagaStepRepository = sagaStepRepository;
        this.spendingPeriodRepository = spendingPeriodRepository;
        this.outboxRepository = outboxRepository;
        this.clock = clock;
        this.period = period;
        this.ignoredAfterCompensation = Counter.builder("saga.step.ignored")
                .description("Saga requests ignored because their step was already compensated")
                .tag("step", PLACEMENT_STEP)
                .register(meterRegistry);
    }

    /**
     * Start of the aligned period bucket that contains the given instant.
     */
    OffsetDateTime periodStartOf(Instant instant) {
        long length = period.toMillis();
        long start = Math.floorDiv(instant.toEpochMilli(), length) * length;
        return Instant.ofEpochMilli(start).atOffset(ZoneOffset.UTC);
    }

    /**
     * Forward step of the placement journey (PENDING). Runs once per placement: a redelivery replays
     * the recorded outcome without taking credits or writing another reply, and a request arriving
     * after its compensation is ignored. The credits, the saga_step record and the reply are written
     * in one transaction, so a rolled-back attempt (for example a 40001 that @TransactionBoundary
     * retries) takes nothing.
     */
    @TransactionBoundary
    public BetPlacementJourney acquireSpendingCredits(BetPlacementJourney placement) {
        if (!sagaStepRepository.claim(placement.getEntityId(), PLACEMENT_STEP)) {
            SagaStep step = sagaStepRepository.findForUpdate(placement.getEntityId(), PLACEMENT_STEP)
                    .orElseThrow(() -> new IllegalStateException("saga_step vanished: " + placement.getEntityId()));
            return replay(placement, step);
        }

        Optional<Customer> optionalCustomer = customerRepository.findById(placement.getCustomerId());

        placement.setOrigin("customer-service");

        if (optionalCustomer.isEmpty()) {
            placement.setStatus(Status.REJECTED);
            placement.setStatusDetail("No such customer: " + placement.getCustomerId());
            logger.warn("Bet placement rejected (no customer account): {}", placement);
            return complete(placement, null, null);
        }

        Customer customer = optionalCustomer.get();

        if (!Status.APPROVED.equals(customer.getStatus())) {
            placement.setStatus(Status.REJECTED);
            placement.setStatusDetail("Customer not approved (" + customer.getStatus() + ")");
            logger.warn("Bet placement rejected (customer not approved): {}", placement);
            return complete(placement, null, null);
        }

        placement.setCustomerName(customer.getName());
        placement.setJurisdiction(customer.getJurisdiction());

        Money stake = placement.getStake();
        Money budget = customer.getSpendingBudget();

        if (stake == null || stake.getAmount().signum() <= 0 || !stake.isSameCurrency(budget)) {
            placement.setStatus(Status.REJECTED);
            placement.setStatusDetail("Invalid stake for a spending budget in " + budget.getCurrency() + ": " + stake);
            logger.warn("Bet placement rejected (invalid stake): {}", placement);
            return complete(placement, null, null);
        }

        if (stake.isGreaterThan(budget)) {
            placement.setStatus(Status.REJECTED);
            placement.setStatusDetail("Stake above the spending budget: " + describe(budget));
            logger.warn("Bet placement rejected (stake above the spending budget): {}", placement);
            return complete(placement, null, null);
        }

        Optional<OffsetDateTime> acquired = spendingPeriodRepository.acquire(
                placement.getCustomerId(), periodStartOf(clock.instant()), stake, budget);

        if (acquired.isPresent()) {
            placement.setStatus(Status.APPROVED);
            placement.setStatusDetail("Within spending budget: " + describe(budget));
            logger.info("Bet placement approved (in spending budget): {}", placement);
            return complete(placement, stake, acquired.get());
        }

        placement.setStatus(Status.REJECTED);
        placement.setStatusDetail("Exhausted spending budget: " + describe(budget));
        logger.warn("Bet placement rejected (exhausted spending budget): {}", placement);
        return complete(placement, null, null);
    }

    /**
     * Compensation of the placement step (ROLLBACK). Gives back exactly the credits the forward step
     * took, to the period it took them in (recorded in saga_step), only once, in this transaction. A
     * rollback arriving first is recorded so the late request is ignored.
     */
    @TransactionBoundary
    public void releaseSpendingCredits(BetPlacementJourney placement) {
        if (sagaStepRepository.insertCompensated(placement.getEntityId(), PLACEMENT_STEP)) {
            logger.info("Bet placement reversal before its request (recorded, nothing to release): {}", placement);
            return;
        }

        SagaStep step = sagaStepRepository.findForUpdate(placement.getEntityId(), PLACEMENT_STEP)
                .orElseThrow(() -> new IllegalStateException("saga_step vanished: " + placement.getEntityId()));

        if (step.state() == SagaStep.State.COMPENSATED) {
            logger.debug("Bet placement reversal already applied: {}", placement);
            return;
        }

        sagaStepRepository.markCompensated(placement.getEntityId(), PLACEMENT_STEP);

        if (step.outcome() != Status.APPROVED || step.amount() == null || step.periodStart() == null) {
            logger.info("Bet placement reversal (no credits were taken): {}", placement);
            return;
        }

        if (spendingPeriodRepository.release(placement.getCustomerId(), step.periodStart(), step.amount())) {
            logger.info("Bet placement reversal (released spending credits): {}", placement);
        } else {
            logger.info("Bet placement reversal (spending period {} no longer kept): {}", step.periodStart(),
                    placement);
        }
    }

    private String describe(Money budget) {
        return budget + " / " + period.toSeconds() + "s";
    }

    private BetPlacementJourney replay(BetPlacementJourney placement, SagaStep step) {
        if (step.state() == SagaStep.State.COMPENSATED) {
            ignoredAfterCompensation.increment();
            logger.info("Bet placement request ignored, step already compensated: {}", placement);
            placement.setStatus(Status.REJECTED);
            placement.setStatusDetail("Ignored: already compensated");
            placement.setOrigin("customer-service");
            return placement;
        }
        logger.debug("Bet placement request redelivered, replaying recorded outcome {}: {}", step.outcome(), placement);
        placement.setStatus(step.outcome());
        placement.setStatusDetail("Replayed: " + step.outcome());
        placement.setOrigin("customer-service");
        return placement;
    }

    private BetPlacementJourney complete(BetPlacementJourney placement, Money creditsTaken,
                                         OffsetDateTime periodStart) {
        sagaStepRepository.complete(placement.getEntityId(), PLACEMENT_STEP, placement.getStatus(),
                creditsTaken, creditsTaken == null ? null : periodStart);
        outboxRepository.writeEvent(placement, "placement");
        return placement;
    }
}
