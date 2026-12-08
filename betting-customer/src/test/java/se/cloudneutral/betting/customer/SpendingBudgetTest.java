package se.cloudneutral.betting.customer;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.core.test.MutableClock;
import se.cloudneutral.betting.customer.service.SpendingBudgetService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

/**
 * Spending budgets in the customer database ({@code spending_period}), through the real service and
 * its transaction aspects. The service clock is a {@link MutableClock} that only moves when a test
 * moves it, so a test crosses a period only on purpose.
 */
@IntegrationTest
@Import(SpendingBudgetTest.FixedClock.class)
class SpendingBudgetTest {
    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return MutableClock.startingAt(Instant.parse("2026-06-01T10:15:00Z"));
        }
    }

    private static final Logger logger = LoggerFactory.getLogger(SpendingBudgetTest.class);

    @Autowired
    private SpendingBudgetService spendingBudgetService;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private MutableClock clock;

    @MockitoSpyBean
    private OutboxRepository outboxRepository;

    @Value("${app.spending.period:PT1M}")
    private Duration period;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
    }

    private UUID customerWithBudget(String budget) {
        UUID customerId = UUID.randomUUID();
        jdbc.update("INSERT INTO customer (id, email, name, jurisdiction, status, spending_budget_amount, "
                    + "spending_budget_currency) VALUES (?, ?, 'Ada', 'SE', 'APPROVED', ?, 'USD')",
                customerId, "ada-" + customerId + "@betting.com", new BigDecimal(budget));
        return customerId;
    }

    private static BetPlacementJourney placement(UUID customerId, String stake, Status status) {
        UUID betId = UUID.randomUUID();
        BetPlacementJourney placement = new BetPlacementJourney();
        placement.setEventId(betId);
        placement.setEntityId(betId);
        placement.setCustomerId(customerId);
        placement.setStake(Money.of(stake, Money.USD));
        placement.setStatus(status);
        placement.setOrigin("betting-wagering");
        return placement;
    }

    private static BetPlacementJourney rollbackOf(BetPlacementJourney original) {
        BetPlacementJourney rollback = placement(original.getCustomerId(),
                original.getStake().getAmount().toPlainString(), Status.ROLLBACK);
        rollback.setEventId(original.getEventId());
        rollback.setEntityId(original.getEntityId());
        return rollback;
    }

    /**
     * A second, independent instance of the service, with its own transaction and retry proxies:
     * what another customer-service process (or this one after a restart) would run.
     */
    private SpendingBudgetService newInstance() {
        SpendingBudgetService instance = applicationContext.getAutowireCapableBeanFactory()
                .createBean(SpendingBudgetService.class);
        assertThat(AopUtils.isAopProxy(instance)).isTrue();
        assertThat(AopTestUtils.<Object>getUltimateTargetObject(instance))
                .isNotSameAs(AopTestUtils.getUltimateTargetObject(spendingBudgetService));
        return instance;
    }

    private Map<String, Object> spentByPeriod(UUID customerId) {
        return jdbc.queryForMap("SELECT count(*) AS periods, coalesce(sum(spent), 0) AS spent FROM spending_period "
                                + "WHERE customer_id = ?", customerId);
    }

    private OffsetDateTime periodStartNow() {
        long length = period.toMillis();
        return Instant.ofEpochMilli(Math.floorDiv(clock.millis(), length) * length).atOffset(ZoneOffset.UTC);
    }

    private BigDecimal spentIn(UUID customerId, OffsetDateTime periodStart) {
        return jdbc.queryForObject("SELECT spent FROM spending_period WHERE customer_id = ? AND period_start = ?",
                BigDecimal.class, customerId, periodStart);
    }

    @Test
    void twoInstancesOnOneDatabaseNeverExceedTheBudget() throws Exception {
        UUID customerId = customerWithBudget("1000.00");
        List<SpendingBudgetService> instances = List.of(spendingBudgetService, newInstance());
        int placements = 20; // 100.00 each: twice the budget
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Status>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < placements; i++) {
                SpendingBudgetService instance = instances.get(i % 2);
                results.add(executor.submit(() -> {
                    start.await();
                    try {
                        return instance.acquireSpendingCredits(placement(customerId, "100.00", Status.PENDING))
                                .getStatus();
                    } catch (RuntimeException e) {
                        return null; // retries exhausted under contention: no reply, nothing taken
                    }
                }));
            }
            start.countDown();
        }
        int approved = 0;
        int failed = 0;
        for (Future<Status> result : results) {
            Status status = result.get();
            if (status == Status.APPROVED) {
                approved++;
            } else if (status == null) {
                failed++;
            }
        }

        logger.info("Concurrent placements: {} approved, {} exhausted their retries, {} rejected",
                approved, failed, placements - approved - failed);

        Map<String, Object> spent = spentByPeriod(customerId);
        assertThat(spent.get("periods")).isEqualTo(1L);
        assertThat((BigDecimal) spent.get("spent")).isLessThanOrEqualTo(new BigDecimal("1000.00"));
        assertThat((BigDecimal) spent.get("spent")).isEqualByComparingTo(
                new BigDecimal(approved).multiply(new BigDecimal("100.00")));
        if (failed == 0) {
            assertThat(approved).isEqualTo(10);
        }
    }

    @Test
    void budgetSurvivesARestart() {
        // The it profile cleans the database whenever a context starts, so a restarted service is a
        // new instance here: nothing is held in memory any more, so that is all a restart changes
        UUID customerId = customerWithBudget("1000.00");
        assertThat(spendingBudgetService.acquireSpendingCredits(placement(customerId, "600.00", Status.PENDING))
                .getStatus()).isEqualTo(Status.APPROVED);

        SpendingBudgetService restarted = newInstance();

        assertThat(restarted.acquireSpendingCredits(placement(customerId, "500.00", Status.PENDING)).getStatus())
                .isEqualTo(Status.REJECTED);
        assertThat(restarted.acquireSpendingCredits(placement(customerId, "400.00", Status.PENDING)).getStatus())
                .isEqualTo(Status.APPROVED);
    }

    @Test
    void releaseIntoAnOldPeriodLeavesTheCurrentOneAlone() {
        UUID customerId = customerWithBudget("1000.00");
        BetPlacementJourney first = placement(customerId, "100.00", Status.PENDING);
        spendingBudgetService.acquireSpendingCredits(first);
        OffsetDateTime oldPeriod = periodStartNow();

        clock.advance(period); // the next period
        spendingBudgetService.acquireSpendingCredits(placement(customerId, "300.00", Status.PENDING));
        OffsetDateTime currentPeriod = periodStartNow();

        spendingBudgetService.releaseSpendingCredits(rollbackOf(first));

        assertThat(currentPeriod).isEqualTo(oldPeriod.plus(period));
        assertThat(spentIn(customerId, oldPeriod)).isEqualByComparingTo("0.00");
        assertThat(spentIn(customerId, currentPeriod)).isEqualByComparingTo("300.00");
    }

    @Test
    void retriedAttemptAfterA40001TakesCreditsOnce() {
        UUID customerId = customerWithBudget("1000.00");
        BetPlacementJourney placement = placement(customerId, "600.00", Status.PENDING);
        // The first attempt fails with a serialization failure after taking the credits (at the outbox
        // write, the last statement of the transaction); @TransactionBoundary retries it
        AtomicInteger calls = new AtomicInteger();
        OutboxRepository spy = AopTestUtils.getUltimateTargetObject(outboxRepository);
        doAnswer(invocation -> {
            if (calls.getAndIncrement() == 0) {
                throw new TransientDataAccessResourceException("forced",
                        new SQLException("restart transaction (forced by test)", "40001"));
            }
            return invocation.callRealMethod();
        }).when(spy).writeEvent(any(), eq("placement"));

        assertThat(spendingBudgetService.acquireSpendingCredits(placement).getStatus()).isEqualTo(Status.APPROVED);

        assertThat(calls.get()).isEqualTo(2);
        assertThat((BigDecimal) spentByPeriod(customerId).get("spent")).isEqualByComparingTo("600.00");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM saga_step WHERE saga_id = ?", Long.class,
                placement.getEntityId())).isOne();
        assertThat(spendingBudgetService.acquireSpendingCredits(placement(customerId, "500.00", Status.PENDING))
                .getStatus()).isEqualTo(Status.REJECTED);
    }
}
