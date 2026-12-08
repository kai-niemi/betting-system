package se.cloudneutral.betting.wallet;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.BetSettlementJourney;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.aspect.TransactionRetryPredicate;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wallet.saga.BettingProcessor;
import se.cloudneutral.betting.wallet.saga.RegistrationProcessor;
import se.cloudneutral.betting.wallet.service.TransferIds;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ledger invariants against wallet_it. Invariants are asserted with SQL, not through the
 * services under test. Each registered customer starts with the 250.00 welcome bonus.
 */
@IntegrationTest
class LedgerInvariantsTest {
    private static final Logger logger = LoggerFactory.getLogger(LedgerInvariantsTest.class);

    @Autowired
    private RegistrationProcessor registrationProcessor;

    @Autowired
    private BettingProcessor bettingProcessor;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;

    private final ListAppender<ILoggingEvent> retryLog = new ListAppender<>();

    private final ch.qos.logback.classic.Logger retryLogger =
            (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(TransactionRetryPredicate.class);

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        retryLog.start();
        retryLogger.addAppender(retryLog);
    }

    @AfterEach
    void assertInvariants() {
        retryLogger.detachAppender(retryLog);

        // Double entry: all balances sum to zero per currency
        List<Map<String, Object>> sums = jdbc.queryForList(
                "SELECT currency, sum(balance) AS total FROM account GROUP BY currency");
        assertThat(sums).allSatisfy(row ->
                assertThat((BigDecimal) row.get("total")).as("sum of balances in " + row.get("currency")).isZero());
        // Customer (liability) accounts never go negative
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM account WHERE account_class = 'CUSTOMER' AND balance < 0", Long.class)).isZero();
        // Every transaction balances per currency
        assertThat(jdbc.queryForList(
                "SELECT transaction_id FROM transaction_item GROUP BY transaction_id, currency HAVING sum(amount) <> 0"))
                .isEmpty();
    }

    // --- helpers

    private static Money usd(String amount) {
        return Money.of(amount, Money.USD);
    }

    private UUID registerCustomer() {
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEventId(UUID.randomUUID());
        journey.setEntityId(journey.getEventId());
        journey.setName("customer-" + journey.getEntityId());
        journey.setJurisdiction(Jurisdiction.SE);
        journey.setStatus(Status.PENDING);
        registrationProcessor.createAccounts(journey);
        return journey.getEntityId();
    }

    private static BetPlacementJourney placement(UUID eventId, UUID customerId, String stake, Status status,
                                                 String origin) {
        BetPlacementJourney placement = new BetPlacementJourney();
        placement.setEventId(eventId);
        placement.setEntityId(eventId);
        placement.setCustomerId(customerId);
        placement.setRaceId(UUID.randomUUID());
        placement.setStake(usd(stake));
        placement.setStatus(status);
        placement.setOrigin(origin);
        return placement;
    }

    private BigDecimal balanceOf(UUID customerId) {
        return jdbc.queryForObject("SELECT balance FROM account WHERE foreign_id = ?", BigDecimal.class, customerId);
    }

    private long transactionCount(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM transaction WHERE id = ?", Long.class, id);
    }

    private long itemCount(UUID transactionId) {
        return jdbc.queryForObject("SELECT count(*) FROM transaction_item WHERE transaction_id = ?", Long.class,
                transactionId);
    }

    private long customerItemCount(UUID customerId) {
        return jdbc.queryForObject("SELECT count(*) FROM transaction_item ti JOIN account a ON a.id = ti.account_id "
                                   + "WHERE a.foreign_id = ?", Long.class, customerId);
    }

    private long transientRetries() {
        return retryLog.list.stream()
                .filter(e -> e.getFormattedMessage().startsWith("Transient SQL exception detected"))
                .count();
    }

    // --- tests

    @Test
    void sequenceOfTransfersKeepsTheLedgerBalanced() {
        UUID alice = registerCustomer();
        UUID bob = registerCustomer();

        UUID wager1 = UUID.randomUUID();
        UUID wager2 = UUID.randomUUID();
        bettingProcessor.placeWager(placement(wager1, alice, "20.00", Status.PENDING, "betting-wagering"));
        bettingProcessor.placeWager(placement(wager2, bob, "30.00", Status.PENDING, "betting-wagering"));
        bettingProcessor.cancelWager(placement(wager2, bob, "30.00", Status.ROLLBACK, "customer-service"));

        BetSettlementJourney payout = new BetSettlementJourney();
        payout.setEventId(UUID.randomUUID());
        payout.setEntityId(wager1);
        payout.setCustomerId(alice);
        payout.setPayout(usd("62.00"));
        payout.setStatus(Status.PENDING);
        bettingProcessor.transferPayout(payout);

        assertThat(balanceOf(alice)).isEqualByComparingTo("292.00"); // 250 - 20 + 62
        assertThat(balanceOf(bob)).isEqualByComparingTo("250.00");   // 250 - 30 + 30
        // invariants are asserted after each test
    }

    @Test
    void wagerRollbackRestoresTheBalanceWithTwoTransactions() {
        // Against the real database: the reversal has its own deterministic id
        UUID customer = registerCustomer();
        UUID betId = UUID.randomUUID();

        bettingProcessor.placeWager(placement(betId, customer, "20.00", Status.PENDING, "betting-wagering"));
        assertThat(balanceOf(customer)).isEqualByComparingTo("230.00");

        bettingProcessor.cancelWager(placement(betId, customer, "20.00", Status.ROLLBACK, "customer-service"));
        bettingProcessor.cancelWager(placement(betId, customer, "20.00", Status.ROLLBACK, "customer-service"));

        assertThat(balanceOf(customer)).isEqualByComparingTo("250.00");
        assertThat(transactionCount(betId)).isEqualTo(1);
        assertThat(transactionCount(TransferIds.reversalOf(betId))).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT transaction_type FROM transaction WHERE id = ?", String.class,
                TransferIds.reversalOf(betId))).isEqualTo("bet-wager-reversal");
    }

    @Test
    void redeliveredWagerIsBookedOnce() {
        // The replay returns the existing transaction without a second ledger entry
        UUID customer = registerCustomer();
        UUID betId = UUID.randomUUID();

        bettingProcessor.placeWager(placement(betId, customer, "20.00", Status.PENDING, "betting-wagering"));
        bettingProcessor.placeWager(placement(betId, customer, "20.00", Status.PENDING, "betting-wagering"));

        assertThat(balanceOf(customer)).isEqualByComparingTo("230.00");
        assertThat(transactionCount(betId)).isEqualTo(1);
        assertThat(itemCount(betId)).isEqualTo(2);
    }

    @Test
    void concurrentDeliveriesOfTheSameWagerBookOnce() throws Exception {
        // Two threads submit the same request at once, several rounds
        UUID customer = registerCustomer();
        int rounds = 10;

        for (int round = 0; round < rounds; round++) {
            UUID betId = UUID.randomUUID();
            CountDownLatch start = new CountDownLatch(1);
            List<Callable<Status>> tasks = List.of(
                    () -> {
                        start.await();
                        return bettingProcessor.placeWager(
                                placement(betId, customer, "1.00", Status.PENDING, "betting-wagering")).getStatus();
                    },
                    () -> {
                        start.await();
                        return bettingProcessor.placeWager(
                                placement(betId, customer, "1.00", Status.PENDING, "betting-wagering")).getStatus();
                    });
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<Status>> futures = new ArrayList<>();
                tasks.forEach(task -> futures.add(executor.submit(task)));
                start.countDown();
                for (Future<Status> future : futures) {
                    // Neither delivery fails: the loser is told "already booked"
                    assertThat(future.get(60, TimeUnit.SECONDS)).isEqualTo(Status.APPROVED);
                }
            }
            assertThat(transactionCount(betId)).as("round " + round).isEqualTo(1);
            assertThat(itemCount(betId)).as("round " + round).isEqualTo(2);
        }

        assertThat(balanceOf(customer)).isEqualByComparingTo(
                new BigDecimal("250.00").subtract(BigDecimal.valueOf(rounds)));
        logger.info("Concurrent duplicate deliveries: {} rounds, {} transient retries", rounds, transientRetries());
    }

    @Test
    void concurrentWagersOnOneAccountStayWithinTheBalance() throws Exception {
        // N concurrent wagers of 25.00 against a 250.00 balance, so at most 10 fit. N stays below the pool size (32) so
        // connection waits don't mix into the measurement.
        UUID customer = registerCustomer();
        int n = 24;
        CountDownLatch start = new CountDownLatch(1);

        List<Long> latenciesMillis = Collections.synchronizedList(new ArrayList<>());
        List<UUID> wagerIds = new ArrayList<>();
        List<Callable<Status>> tasks = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            UUID wagerId = UUID.randomUUID();
            wagerIds.add(wagerId);
            tasks.add(() -> {
                start.await();
                long t0 = System.nanoTime();
                try {
                    return bettingProcessor.placeWager(
                            placement(wagerId, customer, "25.00", Status.PENDING, "betting-wagering")).getStatus();
                } finally {
                    latenciesMillis.add(Duration.ofNanos(System.nanoTime() - t0).toMillis());
                }
            });
        }

        int approved = 0;
        int rejected = 0;
        int failed = 0;
        long wallStart = System.nanoTime();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Status>> futures = new ArrayList<>();
            tasks.forEach(task -> futures.add(executor.submit(task)));
            start.countDown();
            for (Future<Status> future : futures) {
                try {
                    Status status = future.get(120, TimeUnit.SECONDS);
                    if (status == Status.APPROVED) {
                        approved++;
                    } else {
                        rejected++;
                    }
                } catch (java.util.concurrent.ExecutionException e) {
                    failed++; // retries exhausted
                    logger.warn("Wager failed: {}", e.getCause().toString());
                }
            }
        }
        long wallMillis = Duration.ofNanos(System.nanoTime() - wallStart).toMillis();

        List<Long> sorted = latenciesMillis.stream().sorted().toList();
        long p50 = sorted.get((int) Math.ceil(0.50 * sorted.size()) - 1);
        long p99 = sorted.get((int) Math.ceil(0.99 * sorted.size()) - 1);
        logger.info(
                "Contention: n={} approved={} rejected={} failed={} retries={} p50={}ms p99={}ms max={}ms wall={}ms",
                n, approved, rejected, failed, transientRetries(), p50, p99, sorted.getLast(), wallMillis);

        assertThat(approved).isLessThanOrEqualTo(10);
        assertThat(balanceOf(customer)).isEqualByComparingTo(
                new BigDecimal("250.00").subtract(new BigDecimal("25.00").multiply(BigDecimal.valueOf(approved))));
        assertThat(customerItemCount(customer)).isEqualTo(1 + approved); // welcome bonus + one item per approved wager
        assertThat(approved + rejected + failed).isEqualTo(n);

        // Per wager, the participant outcome, its outbox reply and the ledger agree: a booked wager is
        // APPROVED with an approved reply; an unbooked one is an explicit insufficient-funds rejection, or,
        // if its retries were exhausted, left no saga_step row and no reply (all rolled back together)
        int booked = 0;
        int rejectedReplies = 0;
        for (UUID wagerId : wagerIds) {
            List<String> outcomes = jdbc.queryForList(
                    "SELECT outcome FROM saga_step WHERE saga_id = ? AND step = 'placement.wager'", String.class,
                    wagerId);
            List<Map<String, Object>> replies = jdbc.queryForList(
                    "SELECT payload->>'status' AS status, payload->>'statusDetail' AS detail FROM outbox WHERE id = ?",
                    wagerId);
            if (transactionCount(wagerId) == 1) {
                booked++;
                assertThat(itemCount(wagerId)).as("items of " + wagerId).isEqualTo(2);
                assertThat(outcomes).as("saga_step of " + wagerId).containsExactly("APPROVED");
                assertThat(replies).as("reply of " + wagerId).singleElement()
                        .satisfies(r -> assertThat(r).containsEntry("status", "approved"));
            } else if (outcomes.isEmpty()) {
                assertThat(replies).as("reply of failed " + wagerId).isEmpty();
            } else {
                rejectedReplies++;
                assertThat(outcomes).as("saga_step of " + wagerId).containsExactly("REJECTED");
                assertThat(replies).as("reply of " + wagerId).singleElement().satisfies(r -> {
                    assertThat(r).containsEntry("status", "rejected");
                    assertThat((String) r.get("detail")).startsWith("Insufficient funds");
                });
            }
        }
        assertThat(booked).isEqualTo(approved);
        assertThat(rejectedReplies).isEqualTo(rejected);
    }
}
