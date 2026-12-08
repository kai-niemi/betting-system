package se.cloudneutral.betting.wagering;

import java.util.ArrayList;
import java.util.List;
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

import se.cloudneutral.betting.api.event.BetPlacementEvent;
import se.cloudneutral.betting.api.event.EventType;
import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.BetSettlementJourney;
import se.cloudneutral.betting.api.model.Outcome;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wagering.saga.SagaReaper;
import se.cloudneutral.betting.wagering.service.BetPlacementService;
import se.cloudneutral.betting.wagering.service.BetSettlementService;
import se.cloudneutral.betting.wagering.service.PlacementsInFlightException;
import se.cloudneutral.betting.wagering.service.RaceClosedException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Settlement against the database. Wallet replies are not part of
 * this module, so "one payout per bet" is asserted as one settlement saga and one payout request
 * (with the stable id the wallet books under) per winning bet.
 */
@IntegrationTest
class SettlementSagaTest {
    @Autowired
    private DataSource dataSource;

    @Autowired
    private BetSettlementService betSettlementService;

    @Autowired
    private SagaReaper sagaReaper;

    @Autowired
    private BetPlacementService betPlacementService;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
    }

    /**
     * A fresh race of its own, so tests never share one, with approved bets.
     */
    private UUID raceWithApprovedBets(int bets) {
        UUID raceId = UUID.randomUUID();
        jdbc.update("INSERT INTO race (id, track, horse, odds) VALUES (?, 'it-track', 'it-horse', 2.0)", raceId);
        for (int i = 0; i < bets; i++) {
            jdbc.update("INSERT INTO bet (id, race_id, customer_id, stake, stake_currency, bet_type, placement_status) "
                        + "VALUES (?, ?, ?, 10.00, 'USD', 'WIN', 'APPROVED')",
                    UUID.randomUUID(), raceId, UUID.randomUUID());
        }
        return raceId;
    }

    /**
     * A bet on the race whose placement saga is still waiting for its replies.
     */
    private UUID placementInFlightOn(UUID raceId) {
        UUID betId = UUID.randomUUID();
        jdbc.update("INSERT INTO bet (id, race_id, customer_id, stake, stake_currency, bet_type, placement_status) "
                    + "VALUES (?, ?, ?, 5.00, 'USD', 'WIN', 'PENDING')", betId, raceId, UUID.randomUUID());
        jdbc.update("INSERT INTO saga (id, type, state, deadline, created_at, updated_at) "
                    + "VALUES (?, 'placement', 'AWAITING_REPLIES', now() + INTERVAL '7 minutes', now(), now())", betId);
        return betId;
    }

    private static BetPlacementEvent placementReply(UUID betId, Status status) {
        BetPlacementJourney journey = new BetPlacementJourney();
        journey.setEventId(betId);
        journey.setEntityId(betId);
        journey.setStatus(status);
        return new BetPlacementEvent(betId, EventType.INSERT, journey);
    }

    private List<UUID> betIds(UUID raceId) {
        return jdbc.queryForList("SELECT id FROM bet WHERE race_id = ?", UUID.class, raceId);
    }

    private long settlementSagas(UUID betId) {
        return jdbc.queryForObject("SELECT count(*) FROM saga WHERE id = ? AND type = 'settlement'", Long.class, betId);
    }

    private long payoutRequests(UUID betId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM outbox WHERE aggregate_type = 'settlement' AND aggregate_id = ?",
                Long.class, betId);
    }

    @Test
    void winningBetsGetOnePayoutRequestEachWithAStableId() {
        UUID raceId = raceWithApprovedBets(3);

        betSettlementService.settleBets(raceId, Outcome.WIN);

        for (UUID betId : betIds(raceId)) {
            assertThat(settlementSagas(betId)).isOne();
            assertThat(jdbc.queryForObject(
                    "SELECT id FROM outbox WHERE aggregate_type = 'settlement' AND aggregate_id = ?",
                    UUID.class, betId)).isEqualTo(SagaIds.settlementIdOf(betId));
        }
    }

    @Test
    void losingBetsAreSettledWithoutSagaOrEvent() {
        UUID raceId = raceWithApprovedBets(2);

        betSettlementService.settleBets(raceId, Outcome.LOSE);

        for (UUID betId : betIds(raceId)) {
            assertThat(jdbc.queryForObject("SELECT settled AND settlement_status = 'APPROVED' FROM bet WHERE id = ?",
                    Boolean.class, betId)).isTrue();
            assertThat(settlementSagas(betId)).isZero();
            assertThat(payoutRequests(betId)).isZero();
        }
    }

    @Test
    void settlingARaceTwiceIsRejectedAndWritesNothingNew() {
        // A second settlement must not write new payout requests
        UUID raceId = raceWithApprovedBets(2);
        betSettlementService.settleBets(raceId, Outcome.WIN);

        assertThatThrownBy(() -> betSettlementService.settleBets(raceId, Outcome.WIN))
                .isInstanceOf(RaceClosedException.class);

        for (UUID betId : betIds(raceId)) {
            assertThat(settlementSagas(betId)).isOne();
            assertThat(payoutRequests(betId)).isOne();
        }
    }

    @Test
    void settlementIsRefusedWhileAPlacementIsInFlight() {
        UUID raceId = raceWithApprovedBets(1);
        placementInFlightOn(raceId);

        assertThatThrownBy(() -> betSettlementService.settleBets(raceId, Outcome.WIN))
                .isInstanceOf(PlacementsInFlightException.class);

        assertThat(jdbc.queryForObject("SELECT outcome FROM race WHERE id = ?", String.class, raceId))
                .isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM saga s JOIN bet b ON b.id = s.id "
                                       + "WHERE b.race_id = ? AND s.type = 'settlement'", Long.class, raceId)).isZero();
    }

    @Test
    void onceThePlacementIsDecidedTheSettlementIncludesItsBet() {
        UUID raceId = raceWithApprovedBets(1);
        UUID inFlight = placementInFlightOn(raceId);
        assertThatThrownBy(() -> betSettlementService.settleBets(raceId, Outcome.WIN))
                .isInstanceOf(PlacementsInFlightException.class);

        assertThat(betPlacementService.confirmPlacement(placementReply(inFlight, Status.APPROVED),
                placementReply(inFlight, Status.APPROVED))).isPresent();
        betSettlementService.settleBets(raceId, Outcome.WIN);

        assertThat(betIds(raceId)).hasSize(2).contains(inFlight);
        for (UUID betId : betIds(raceId)) {
            assertThat(settlementSagas(betId)).isOne();
            assertThat(payoutRequests(betId)).isOne();
        }
    }

    @Test
    void concurrentSettlementsOfARaceSettleItOnce() throws Exception {
        UUID raceId = raceWithApprovedBets(3);
        int n = 4;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < n; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    try {
                        betSettlementService.settleBets(raceId, Outcome.WIN);
                        return true;
                    } catch (RaceClosedException e) {
                        return false;
                    }
                }));
            }
            start.countDown();
        }
        List<Boolean> settled = new ArrayList<>();
        for (Future<Boolean> f : results) {
            settled.add(f.get());
        }

        assertThat(settled).containsOnlyOnce(true);
        for (UUID betId : betIds(raceId)) {
            assertThat(settlementSagas(betId)).isOne();
            assertThat(payoutRequests(betId)).isOne();
        }
    }

    @Test
    void reaperResendsAnUnconfirmedPayoutUntilConfirmed() {
        UUID raceId = raceWithApprovedBets(1);
        betSettlementService.settleBets(raceId, Outcome.WIN);
        UUID betId = betIds(raceId).getFirst();

        jdbc.update("UPDATE saga SET deadline = now() - INTERVAL '1 minute' WHERE id = ? AND type = 'settlement'",
                betId);
        sagaReaper.reap();

        assertThat(jdbc.queryForObject("SELECT attempts FROM saga WHERE id = ? AND type = 'settlement'", Integer.class,
                betId))
                .isOne();
        // Same row, same id: the wallet books the payout once however often it is sent
        assertThat(payoutRequests(betId)).isOne();
        assertThat(jdbc.queryForObject("SELECT payload ->> 'statusDetail' FROM outbox WHERE aggregate_id = ? "
                                       + "AND aggregate_type = 'settlement'", String.class, betId))
                .isEqualTo("Payout re-sent, attempt 2");

        // No cap on the re-sends: an unconfirmed payout is still re-sent after many attempts
        jdbc.update("UPDATE saga SET attempts = 20, deadline = now() - INTERVAL '1 minute' "
                    + "WHERE id = ? AND type = 'settlement'", betId);
        sagaReaper.reap();

        assertThat(
                jdbc.queryForObject("SELECT state FROM saga WHERE id = ? AND type = 'settlement'", String.class, betId))
                .isEqualTo("AWAITING_PAYOUT");
        assertThat(jdbc.queryForObject("SELECT attempts FROM saga WHERE id = ? AND type = 'settlement'", Integer.class,
                betId))
                .isEqualTo(21);
        assertThat(jdbc.queryForObject("SELECT payload ->> 'statusDetail' FROM outbox WHERE aggregate_id = ? "
                                       + "AND aggregate_type = 'settlement'", String.class, betId))
                .isEqualTo("Payout re-sent, attempt 22");
    }

    @Test
    void payoutRejectedByTheWalletIsAbandonedAndNotResent() {
        UUID raceId = raceWithApprovedBets(1);
        betSettlementService.settleBets(raceId, Outcome.WIN);
        UUID betId = betIds(raceId).getFirst();

        BetSettlementJourney rejected = new BetSettlementJourney();
        rejected.setEventId(SagaIds.settlementIdOf(betId));
        rejected.setEntityId(betId);
        rejected.setStatus(Status.REJECTED);
        rejected.setStatusDetail("No such customer account");
        rejected.setOrigin("wallet-service");
        betSettlementService.confirmPayout(rejected);

        assertThat(
                jdbc.queryForObject("SELECT state FROM saga WHERE id = ? AND type = 'settlement'", String.class, betId))
                .isEqualTo("ABANDONED");
        assertThat(jdbc.queryForObject("SELECT settled FROM bet WHERE id = ?", Boolean.class, betId)).isFalse();

        // Abandoned sagas are not due: the reaper leaves it alone
        jdbc.update("UPDATE saga SET deadline = now() - INTERVAL '1 minute' WHERE id = ? AND type = 'settlement'",
                betId);
        sagaReaper.reap();
        assertThat(jdbc.queryForObject("SELECT attempts FROM saga WHERE id = ? AND type = 'settlement'", Integer.class,
                betId))
                .isZero();
    }
}
