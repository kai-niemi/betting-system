package se.cloudneutral.betting.wagering.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.Assert;

import se.cloudneutral.betting.api.event.BetPlacementEvent;
import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.OutboxOperation;
import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.core.annotation.TransactionMandatory;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.saga.SagaRepository;
import se.cloudneutral.betting.wagering.domain.Bet;
import se.cloudneutral.betting.wagering.domain.Race;
import se.cloudneutral.betting.wagering.repository.BetRepository;
import se.cloudneutral.betting.wagering.repository.RaceRepository;
import se.cloudneutral.betting.wagering.web.PlacementRequest;

@Service
public class BetPlacementService {
    public static final String SAGA_TYPE = "placement";

    public static final String AWAITING_REPLIES = "AWAITING_REPLIES";

    private static BetPlacementJourney toBetPlacement(Bet bet, UUID raceID) {
        BetPlacementJourney betPlacementJourney = new BetPlacementJourney();
        betPlacementJourney.setEventId(bet.getId());
        betPlacementJourney.setEntityId(bet.getId());
        betPlacementJourney.setStatus(bet.getPlacementStatus());
        betPlacementJourney.setCustomerId(bet.getCustomerId());
        betPlacementJourney.setRaceId(raceID);
        betPlacementJourney.setJurisdiction(bet.getJurisdiction());
        betPlacementJourney.setStake(bet.getStake());
        return betPlacementJourney;
    }

    /**
     * The decision for a pair of participant replies, or empty for a pair this coordinator can't
     * decide (replies are APPROVED or REJECTED; anything else is left to the reaper).
     */
    static Optional<Status> decide(Status wallet, Status customer) {
        if (wallet == Status.APPROVED && customer == Status.APPROVED) {
            return Optional.of(Status.APPROVED);
        }
        if (wallet == Status.REJECTED && customer == Status.REJECTED) {
            return Optional.of(Status.REJECTED);
        }
        if ((wallet == Status.APPROVED && customer == Status.REJECTED)
            || (wallet == Status.REJECTED && customer == Status.APPROVED)) {
            return Optional.of(Status.ROLLBACK);
        }
        return Optional.empty();
    }

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final BetRepository betRepository;

    private final RaceRepository raceRepository;

    private final SagaRepository sagaRepository;

    private final OutboxRepository outboxRepository;

    private final Clock clock;

    private final Duration deadline;

    public BetPlacementService(BetRepository betRepository,
                               RaceRepository raceRepository,
                               SagaRepository sagaRepository,
                               OutboxRepository outboxRepository,
                               Clock clock,
                               @Value("${app.saga.placement-deadline:PT7M}") Duration deadline) {
        this.betRepository = betRepository;
        this.raceRepository = raceRepository;
        this.sagaRepository = sagaRepository;
        this.outboxRepository = outboxRepository;
        this.clock = clock;
        this.deadline = deadline;
    }

    /**
     * Starts the placement journey: the bet, its saga row and the request (through the outbox) in
     * one transaction.
     */
    @TransactionMandatory
    @OutboxOperation(aggregateType = "placement")
    public BetPlacementJourney placeBet(UUID betId, PlacementRequest placementRequest) {
        Assert.isTrue(TransactionSynchronizationManager.isActualTransactionActive(),
                "Expected existing transaction - check advisor @Order");

        if (placementRequest.stake() == null || placementRequest.stake().getAmount().signum() <= 0) {
            throw new InvalidPlacementException("Stake must be positive: " + placementRequest.stake());
        }

        // FOR SHARE: a settlement of the race waits for this placement and then sees it in flight,
        // instead of closing the race under it (SERIALIZABLE would catch that too, as a retry of this
        // transaction)
        Race race = raceRepository.findRaceForShare(placementRequest.raceId())
                .orElseThrow(() -> new NoSuchRaceException("No such race: " + placementRequest.raceId()));
        if (!race.isOpenForBetting()) {
            throw new RaceClosedException("Race is settled (" + race.getOutcome() + "): " + race.getId());
        }

        Bet bet = new Bet();
        bet.setId(betId);
        bet.setRace(race);
        bet.setCustomerId(placementRequest.customerId());
        bet.setBetType(placementRequest.betType());
        bet.setStake(placementRequest.stake());
        bet.setPlacementStatus(Status.PENDING);

        bet = betRepository.save(bet);

        Instant now = clock.instant();
        sagaRepository.start(betId, SAGA_TYPE, AWAITING_REPLIES, now.plus(deadline), now);

        return toBetPlacement(bet, placementRequest.raceId());
    }

    /**
     * Decides a placement from both participants' replies: moves the saga out of
     * AWAITING_REPLIES, updates the bet and writes the decision to the outbox, all in one
     * transaction. A duplicate or late pair (the saga already decided, or timed out) changes nothing.
     *
     * @return the published decision, or empty if nothing was decided
     */
    @TransactionBoundary
    public Optional<BetPlacementJourney> confirmPlacement(BetPlacementEvent fromWallet,
                                                          BetPlacementEvent fromCustomer) {
        BetPlacementJourney walletPayload = fromWallet.getPayload();
        BetPlacementJourney customerPayload = fromCustomer.getPayload();
        UUID betId = walletPayload.getEntityId();

        Optional<Status> decision = decide(walletPayload.getStatus(), customerPayload.getStatus());
        if (decision.isEmpty()) {
            logger.warn("Placement replies can't be decided (wallet {}, customer {}), left to the reaper: {}",
                    walletPayload.getStatus(), customerPayload.getStatus(), betId);
            return Optional.empty();
        }

        if (!sagaRepository.transition(betId, SAGA_TYPE, List.of(AWAITING_REPLIES), decision.get().name(),
                clock.instant())) {
            logger.info("Placement replies ignored, saga already decided or unknown: {}", betId);
            return Optional.empty();
        }

        Bet bet = betRepository.findById(betId)
                .orElseThrow(() -> new IllegalStateException("Saga without bet: " + betId));
        bet.setJurisdiction(customerPayload.getJurisdiction());
        bet.setCustomerName(customerPayload.getCustomerName());
        bet.setPlacementStatus(decision.get());

        // As for registration: a rollback names the rejecting participant's own reason
        String detail = decision.get() == Status.ROLLBACK
                ? (walletPayload.getStatus() == Status.REJECTED ? walletPayload : customerPayload).getStatusDetail()
                : "Wallet " + walletPayload.getStatus() + ", customer " + customerPayload.getStatus();
        BetPlacementJourney journey = publishDecision(bet, detail);
        logger.info("Bet placement decided {}: {}", betId, journey);
        return Optional.of(journey);
    }

    /**
     * Reaper: rolls back a placement whose replies didn't arrive by the deadline. Participants
     * compensate whatever they booked, from their own records.
     *
     * @return false if the saga was decided in the meantime
     */
    @TransactionBoundary
    public boolean rollbackExpired(UUID betId) {
        if (!sagaRepository.transition(betId, SAGA_TYPE, List.of(AWAITING_REPLIES), Status.ROLLBACK.name(),
                clock.instant())) {
            return false;
        }
        Bet bet = betRepository.findById(betId)
                .orElseThrow(() -> new IllegalStateException("Saga without bet: " + betId));
        bet.setPlacementStatus(Status.ROLLBACK);

        BetPlacementJourney journey = publishDecision(bet, "Timed out waiting for replies");
        logger.warn("Bet placement timed out and rolled back {}: {}", betId, journey);
        return true;
    }

    private BetPlacementJourney publishDecision(Bet bet, String detail) {
        bet.setPlacementStatusDetail(detail);
        BetPlacementJourney journey = toBetPlacement(bet, bet.getRace().getId());
        journey.setEventId(SagaIds.decisionIdOf(bet.getId()));
        journey.setStatusDetail(detail);
        journey.setOrigin("betting-wagering");
        outboxRepository.writeEvent(journey, "placement");
        return journey;
    }
}
