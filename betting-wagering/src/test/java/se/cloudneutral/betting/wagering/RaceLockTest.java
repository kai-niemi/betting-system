package se.cloudneutral.betting.wagering;

import java.time.Duration;
import java.util.UUID;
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

import se.cloudneutral.betting.api.model.BetType;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Outcome;
import se.cloudneutral.betting.core.idempotency.IdempotencyRequest;
import se.cloudneutral.betting.core.idempotency.IdempotencyService;
import se.cloudneutral.betting.core.saga.SagaRepository;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wagering.service.BetPlacementService;
import se.cloudneutral.betting.wagering.service.BetSettlementService;
import se.cloudneutral.betting.wagering.service.PlacementsInFlightException;
import se.cloudneutral.betting.wagering.web.PlacementRequest;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

/**
 * Placement and settlement lock the race row: placement FOR SHARE, settlement FOR UPDATE. A
 * settlement waits for a placement in progress and then sees it in flight, instead of closing the
 * race under it (which SERIALIZABLE would turn into a retry of the placement). Placements on one
 * race don't wait for each other.
 * <p>
 * Each test pauses a placement after it has read the race, in {@code SagaRepository.start}.
 */
@IntegrationTest
class RaceLockTest {
    @MockitoSpyBean
    private SagaRepository sagaRepository;

    @Autowired
    private IdempotencyService idempotencyService;

    @Autowired
    private BetPlacementService betPlacementService;

    @Autowired
    private BetSettlementService betSettlementService;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;

    private final CountDownLatch paused = new CountDownLatch(1);

    private final CountDownLatch resume = new CountDownLatch(1);

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
    }

    private UUID openRace() {
        UUID raceId = UUID.randomUUID();
        jdbc.update("INSERT INTO race (id, track, horse, odds) VALUES (?, 'it-track', 'it-horse', 2.0)", raceId);
        return raceId;
    }

    /**
     * Holds the placement of this bet in {@code SagaRepository.start}, after its race read, until
     * {@link #resume} is counted down.
     */
    private void pausePlacementOf(UUID betId) {
        // Stub the spy behind the AOP proxy: start is @TransactionMandatory
        SagaRepository spy = AopTestUtils.getUltimateTargetObject(sagaRepository);
        doAnswer(invocation -> {
            paused.countDown();
            assertThat(resume.await(30, SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(spy).start(eq(betId), eq("placement"), any(), any(), any());
    }

    private void place(UUID betId, UUID raceId) {
        PlacementRequest request = new PlacementRequest(UUID.randomUUID(), raceId,
                Money.of("10.00", Money.USD), BetType.WIN);
        idempotencyService.executeTransactionally(
                new IdempotencyRequest("it", UUID.randomUUID().toString(), "POST", "/api/placement", request),
                betId,
                id -> betPlacementService.placeBet(id, request),
                id -> id);
    }

    @Test
    void settlementWaitsForAPlacementInProgressAndSeesItInFlight() throws Exception {
        UUID raceId = openRace();
        UUID betId = UUID.randomUUID();
        pausePlacementOf(betId);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Future<?> placement = executor.submit(() -> place(betId, raceId));
                assertThat(paused.await(30, SECONDS)).isTrue();

                Future<Object> settlement = executor.submit(() -> {
                    try {
                        betSettlementService.settleBets(raceId, Outcome.WIN);
                        return "settled";
                    } catch (RuntimeException e) {
                        return e;
                    }
                });

                // Blocked on the placement's lock on the race, not settling the race under it
                await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(2))
                        .until(() -> !settlement.isDone());

                resume.countDown();
                placement.get(30, SECONDS);
                assertThat(settlement.get(30, SECONDS)).isInstanceOf(PlacementsInFlightException.class);
            } finally {
                resume.countDown();
            }
        }

        assertThat(jdbc.queryForObject("SELECT outcome FROM race WHERE id = ?", String.class, raceId))
                .isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT placement_status FROM bet WHERE id = ?", String.class, betId))
                .isEqualTo("PENDING");
    }

    @Test
    void placementsOnOneRaceDontWaitForEachOther() throws Exception {
        UUID raceId = openRace();
        UUID pausedBetId = UUID.randomUUID();
        pausePlacementOf(pausedBetId);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Future<?> pausedPlacement = executor.submit(() -> place(pausedBetId, raceId));
                assertThat(paused.await(30, SECONDS)).isTrue();

                // Completes while the first placement still holds its (shared) lock on the race
                UUID betId = UUID.randomUUID();
                executor.submit(() -> place(betId, raceId)).get(10, SECONDS);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM bet WHERE id = ?", Long.class, betId))
                        .isOne();

                resume.countDown();
                pausedPlacement.get(30, SECONDS);
            } finally {
                resume.countDown();
            }
        }
    }
}
