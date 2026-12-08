package se.cloudneutral.betting.wagering.saga;

import java.time.Clock;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.core.saga.Saga;
import se.cloudneutral.betting.core.saga.SagaRepository;
import se.cloudneutral.betting.wagering.service.BetPlacementService;
import se.cloudneutral.betting.wagering.service.BetSettlementService;

/**
 * Acts on journeys past their deadline. A placement whose replies never arrived (or were never
 * paired) is rolled back; a payout without confirmation is sent again until the wallet confirms
 * or rejects it. Each saga is handled in its own transaction, and
 * every change is compare-and-set, so concurrent runs on several instances are safe.
 */
@Component
public class SagaReaper {
    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final SagaRepository sagaRepository;

    private final BetPlacementService betPlacementService;

    private final BetSettlementService betSettlementService;

    private final Clock clock;

    private final int batchSize;

    public SagaReaper(SagaRepository sagaRepository,
                      BetPlacementService betPlacementService,
                      BetSettlementService betSettlementService,
                      Clock clock,
                      @Value("${app.saga.reaper-batch:100}") int batchSize) {
        this.sagaRepository = sagaRepository;
        this.betPlacementService = betPlacementService;
        this.betSettlementService = betSettlementService;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${app.saga.reaper-interval:PT30S}",
            initialDelayString = "${app.saga.reaper-interval:PT30S}")
    public void scheduledRun() {
        reap();
    }

    /**
     * One reaper pass.
     *
     * @return the number of due sagas found
     */
    public int reap() {
        List<Saga> due = findDue();
        for (Saga saga : due) {
            try {
                switch (saga.type()) {
                    case BetPlacementService.SAGA_TYPE -> betPlacementService.rollbackExpired(saga.id());
                    case BetSettlementService.SAGA_TYPE -> betSettlementService.retryPayout(saga.id(), saga.attempts());
                    default -> logger.warn("Unknown saga type: {}", saga);
                }
            } catch (RuntimeException e) {
                logger.warn("Reaper failed on saga {}, will try again next run", saga, e);
            }
        }
        return due.size();
    }

    // The repository opens its own transaction (TransactionRequired): a self-call here isn't proxied
    private List<Saga> findDue() {
        return sagaRepository.findDue(
                List.of(BetPlacementService.AWAITING_REPLIES, BetSettlementService.AWAITING_PAYOUT),
                clock.instant(), batchSize);
    }
}
