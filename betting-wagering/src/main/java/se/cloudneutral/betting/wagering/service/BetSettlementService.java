package se.cloudneutral.betting.wagering.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.http.BetSettlementJourney;
import se.cloudneutral.betting.api.model.Outcome;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.saga.SagaRepository;
import se.cloudneutral.betting.wagering.domain.Bet;
import se.cloudneutral.betting.wagering.domain.Race;
import se.cloudneutral.betting.wagering.repository.BetRepository;
import se.cloudneutral.betting.wagering.repository.RaceRepository;

/**
 * Settlement: wagering records the outcome; a winning bet's payout is a retry-forward step in
 * the wallet, keyed by {@link SagaIds#settlementIdOf(UUID)}, so it is paid at most once however
 * often it is sent. No join, no rollback.
 */
@Service
public class BetSettlementService {
    public static final String SAGA_TYPE = "settlement";

    public static final String AWAITING_PAYOUT = "AWAITING_PAYOUT";

    public static final String PAID = "PAID";

    public static final String ABANDONED = "ABANDONED";

    private static BetSettlementJourney toBetSettlement(Bet bet) {
        BetSettlementJourney betSettlement = new BetSettlementJourney();
        betSettlement.setEventId(SagaIds.settlementIdOf(bet.getId()));
        betSettlement.setEntityId(bet.getId());
        betSettlement.setStatus(Status.PENDING);
        betSettlement.setCustomerId(bet.getCustomerId());
        betSettlement.setPayout(bet.getPayout());
        betSettlement.setJurisdiction(bet.getJurisdiction());
        betSettlement.setOrigin("betting-wagering");
        return betSettlement;
    }

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final BetRepository betRepository;

    private final RaceRepository raceRepository;

    private final OutboxRepository outboxRepository;

    private final SagaRepository sagaRepository;

    private final Clock clock;

    private final Duration deadline;

    public BetSettlementService(BetRepository betRepository,
                                RaceRepository raceRepository,
                                OutboxRepository outboxRepository,
                                SagaRepository sagaRepository,
                                Clock clock,
                                @Value("${app.saga.settlement-deadline:PT2M}") Duration deadline) {
        this.betRepository = betRepository;
        this.raceRepository = raceRepository;
        this.outboxRepository = outboxRepository;
        this.sagaRepository = sagaRepository;
        this.clock = clock;
        this.deadline = deadline;
    }

    @TransactionBoundary
    public void deleteAllInBatch() {
        betRepository.deleteAllInBatch();
        outboxRepository.deleteAllInBatch();
    }

    /**
     * Settles a race once. Only approved placements are settled. A losing bet is settled
     * here and now: nothing moves, so no saga and no event. A winning bet gets a payout request
     * through the outbox and a settlement saga the reaper retries until the wallet confirms.
     *
     * @throws NoSuchRaceException         for an unknown race
     * @throws RaceClosedException         if the race is already settled
     * @throws PlacementsInFlightException if a bet on the race still waits for its placement replies
     */
    @TransactionBoundary
    public void settleBets(UUID raceId, Outcome outcome) {
        if (outcome == null || outcome == Outcome.PENDING) {
            throw new IllegalArgumentException("Settlement outcome must be WIN or LOSE: " + outcome);
        }

        // FOR UPDATE: waits for placements in progress on the race (they hold it FOR SHARE) and for a
        // concurrent settlement, which then finds the race settled
        Race race = raceRepository.findRaceForUpdate(raceId)
                .orElseThrow(() -> new NoSuchRaceException("No such race: " + raceId));
        if (!race.isOpenForBetting()) {
            throw new RaceClosedException("Race is already settled (" + race.getOutcome() + "): " + raceId);
        }
        // A placement still waiting for its replies would be approved after the settlement and never
        // settled. A placement started concurrently held the race lock, so it has committed and is seen
        // here; SERIALIZABLE covers the rest (a placement decided concurrently conflicts, and the retry
        // sees it).
        if (betRepository.existsPlacementInFlight(raceId)) {
            throw new PlacementsInFlightException("Race has placements in flight, settle it once they are "
                                                  + "decided: " + raceId);
        }

        Instant now = clock.instant();

        betRepository.findUnsettledBetsWithRaceId(raceId).forEach(bet -> {
            switch (outcome) {
                case WIN -> {
                    bet.setPayout(bet.getStake().multiply(race.getOdds()).plus(bet.getStake()));
                    bet.setSettlementStatus(Status.PENDING);
                    bet.setSettlementStatusDetail("Payout requested");
                    sagaRepository.start(bet.getId(), SAGA_TYPE, AWAITING_PAYOUT, now.plus(deadline), now);
                    outboxRepository.writeEvent(toBetSettlement(bet), "settlement");
                }
                case LOSE -> {
                    bet.setPayout(bet.getStake().negate());
                    bet.setSettled(true);
                    bet.setSettlementStatus(Status.APPROVED);
                    bet.setSettlementStatusDetail("Lost, nothing to pay");
                }
                default -> throw new IllegalStateException();
            }
        });

        raceRepository.updateRaceOutcome(raceId, outcome);
    }

    /**
     * The wallet's payout reply. APPROVED settles the bet; a duplicate changes nothing. REJECTED (the
     * wallet can't pay, e.g. no such account) abandons the payout, as re-sending would not change the
     * answer; the bet stays unsettled. An approval that arrives after that still settles the bet.
     *
     * @return true if this reply settled the bet
     */
    @TransactionBoundary
    public boolean confirmPayout(BetSettlementJourney reply) {
        UUID betId = reply.getEntityId();
        if (reply.getStatus() == Status.REJECTED) {
            if (sagaRepository.transition(betId, SAGA_TYPE, List.of(AWAITING_PAYOUT), ABANDONED, clock.instant())) {
                betRepository.findById(betId)
                        .orElseThrow(() -> new IllegalStateException("Saga without bet: " + betId))
                        .setSettlementStatusDetail(reply.getStatusDetail());
                logger.warn("Settlement payout rejected by the wallet and abandoned, bet stays unsettled: {}", reply);
            }
            return false;
        }
        if (reply.getStatus() != Status.APPROVED) {
            logger.warn("Payout reply neither approved nor rejected ({}), the reaper will send it again: {}",
                    reply.getStatus(), reply);
            return false;
        }
        if (!sagaRepository.transition(betId, SAGA_TYPE, List.of(AWAITING_PAYOUT, ABANDONED), PAID, clock.instant())) {
            logger.info("Payout reply ignored, bet already settled or unknown: {}", betId);
            return false;
        }
        Bet bet = betRepository.findById(betId)
                .orElseThrow(() -> new IllegalStateException("Saga without bet: " + betId));
        bet.setSettled(true);
        bet.setSettlementStatus(Status.APPROVED);
        bet.setSettlementStatusDetail(reply.getStatusDetail());
        logger.info("Bet settled, payout confirmed: {}", reply);
        return true;
    }

    /**
     * Reaper: sends the payout request again (same event id, so the wallet pays once), with no cap
     * on the attempts; only the wallet's REJECTED reply abandons a payout.
     */
    @TransactionBoundary
    public void retryPayout(UUID betId, int attempts) {
        Instant now = clock.instant();
        if (!sagaRepository.retry(betId, SAGA_TYPE, AWAITING_PAYOUT, attempts, now.plus(deadline), now)) {
            return;
        }
        Bet bet = betRepository.findById(betId)
                .orElseThrow(() -> new IllegalStateException("Saga without bet: " + betId));
        BetSettlementJourney settlement = toBetSettlement(bet);
        // Rewrite the outbox row to trigger another changefeed event (an unchanged rewrite is emitted
        // too; the attempt number is for observability)
        settlement.setStatusDetail("Payout re-sent, attempt " + (attempts + 2));
        bet.setSettlementStatusDetail(settlement.getStatusDetail());
        outboxRepository.writeEvent(settlement, "settlement");
        logger.info("Settlement payout re-sent (attempt {}): {}", attempts + 2, betId);
    }
}
