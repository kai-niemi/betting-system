package se.cloudneutral.betting.wallet.saga;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.BetSettlementJourney;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.OutboxOperation;
import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.wallet.domain.CustomerAccount;
import se.cloudneutral.betting.wallet.domain.OperatorAccount;
import se.cloudneutral.betting.wallet.domain.Transaction;
import se.cloudneutral.betting.wallet.repository.SagaStep;
import se.cloudneutral.betting.wallet.repository.SagaStepRepository;
import se.cloudneutral.betting.wallet.service.AccountService;
import se.cloudneutral.betting.wallet.service.NoSuchAccountException;
import se.cloudneutral.betting.wallet.service.TransferIds;
import se.cloudneutral.betting.wallet.service.TransferRequest;
import se.cloudneutral.betting.wallet.service.TransferService;

@Service
public class BettingProcessor {
    public static final String WAGER_STEP = "placement.wager";

    public static final String PAYOUT_TRANSACTION_TYPE = "bet-wager-payout";

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final AccountService accountService;

    private final TransferService transferService;

    private final SagaStepRepository sagaStepRepository;

    private final Clock clock;

    public BettingProcessor(AccountService accountService, TransferService transferService,
                            SagaStepRepository sagaStepRepository, Clock clock) {
        this.accountService = accountService;
        this.transferService = transferService;
        this.sagaStepRepository = sagaStepRepository;
        this.clock = clock;
    }

    /**
     * Forward step of the placement journey (PENDING). The outcome is decided once and recorded in
     * {@code saga_step} in the same transaction as the wager and the reply, before any funds check:
     * a redelivery replies with the recorded outcome, and a request arriving after its compensation
     * is ignored (REJECTED). A fresh claim whose wager is already booked (its APPROVED record expired)
     * is approved from the ledger. Every delivery gets a reply.
     */
    @TransactionBoundary
    @OutboxOperation(aggregateType = "placement")
    public BetPlacementJourney placeWager(BetPlacementJourney placement) {
        placement.setOrigin("wallet-service");
        UUID sagaId = placement.getEntityId();

        if (!sagaStepRepository.claim(sagaId, WAGER_STEP)) {
            SagaStep step = sagaStepRepository.findForUpdate(sagaId, WAGER_STEP)
                    .orElseThrow(() -> new IllegalStateException("saga_step vanished: " + sagaId));
            return replay(placement, step);
        }

        if (transferService.isBooked(sagaId)) {
            placement.setStatus(Status.APPROVED);
            placement.setStatusDetail("Bet wager already booked");
            logger.info("Bet placement approved from the ledger (wager already booked): {}", placement);
            return complete(placement);
        }

        // Defence in depth: answer an invalid stake with a REJECTED reply, never an exception, so the
        // saga reaches a terminal state instead of stalling behind listener retries
        if (placement.getStake() == null || placement.getStake().getAmount().signum() <= 0) {
            placement.setStatus(Status.REJECTED);
            placement.setStatusDetail("Invalid stake (must be positive): " + placement.getStake());
            logger.warn("Bet placement rejected (invalid stake): {}", placement);
            return complete(placement);
        }

        Optional<CustomerAccount> optional = accountService
                .findCustomerAccountByForeignId(placement.getCustomerId());

        if (optional.isEmpty()) {
            placement.setJurisdiction(placement.getJurisdiction());
            placement.setStatus(Status.REJECTED);
            placement.setStatusDetail("No such customer account: " + placement.getCustomerId());
            logger.warn("Bet placement rejected (no customer account): {}", placement);
            return complete(placement);
        }

        CustomerAccount customerAccount = optional.get();

        if (customerAccount.getBalance().minus(placement.getStake()).isNegative()) {
            placement.setJurisdiction(customerAccount.getJurisdiction());
            placement.setStatus(Status.REJECTED);
            placement.setStatusDetail("Insufficient funds: " + customerAccount.getBalance());
            logger.warn("Bet placement rejected (insufficient funds): {}", placement);
            return complete(placement);
        }

        Optional<OperatorAccount> optionalOperator = accountService
                .findOperatorAccountById(customerAccount.getOperatorId());
        if (optionalOperator.isEmpty()) {
            // A reply, not an exception the listener would retry and skip
            placement.setJurisdiction(customerAccount.getJurisdiction());
            placement.setStatus(Status.REJECTED);
            placement.setStatusDetail("No such operator account: " + customerAccount.getOperatorId());
            logger.warn("Bet placement rejected (no operator account): {}", placement);
            return complete(placement);
        }
        OperatorAccount operatorAccount = optionalOperator.get();

        TransferRequest transferRequest = TransferRequest.builder()
                .withId(placement.getEntityId())
                .withJurisdiction(customerAccount.getJurisdiction())
                .withTransactionType("bet-wager")
                .withBookingDate(LocalDate.now(clock))
                .withTransferDate(LocalDate.now(clock))
                .addLeg()
                .withId(customerAccount.getId())
                .withAmount(placement.getStake().negate())
                .withNote("Bet wager")
                .then()
                .addLeg()
                .withId(operatorAccount.getId())
                .withAmount(placement.getStake())
                .withNote("Bet wager by " + customerAccount.getName())
                .then()
                .build();

        transferService.submitTransferRequest(transferRequest);

        placement.setStatus(Status.APPROVED);
        placement.setJurisdiction(customerAccount.getJurisdiction());
        placement.setStatusDetail("Bet wager withdrawn");
        placement.setOrigin("wallet-service");

        logger.info("Bet placement approved: {}", placement);

        return complete(placement);
    }

    /**
     * Compensation of the wager (ROLLBACK). Records the step as COMPENSATED (a rollback arriving
     * before its wager is recorded, so the wager is ignored when it comes) and reverses only a wager
     * this service actually booked: the wager transaction (id = saga id), which never expires, decides,
     * not the saga_step row. A second rollback changes nothing.
     */
    @TransactionBoundary
    public BetPlacementJourney cancelWager(BetPlacementJourney placement) {
        UUID sagaId = placement.getEntityId();

        placement.setStatus(Status.APPROVED);
        placement.setOrigin("wallet-service");

        if (!sagaStepRepository.insertCompensated(sagaId, WAGER_STEP)) {
            SagaStep step = sagaStepRepository.findForUpdate(sagaId, WAGER_STEP)
                    .orElseThrow(() -> new IllegalStateException("saga_step vanished: " + sagaId));
            if (step.state() == SagaStep.State.COMPENSATED) {
                placement.setStatusDetail("Bet wager reversal already applied");
                logger.debug("Bet placement reversal already applied: {}", placement);
                return placement;
            }
            sagaStepRepository.markCompensated(sagaId, WAGER_STEP);
        }

        if (!transferService.isBooked(sagaId)) {
            placement.setStatusDetail("Bet wager not reversed (no wager booked)");
            logger.info("Bet placement reversal with no wager booked, nothing to reverse: {}", placement);
            return placement;
        }

        CustomerAccount customerAccount = accountService
                .findCustomerAccountByForeignId(placement.getCustomerId())
                .orElseThrow(() -> new NoSuchAccountException(placement.getCustomerId()));

        OperatorAccount operatorAccount = accountService
                .findOperatorAccountById(customerAccount.getOperatorId())
                .orElseThrow(() -> new NoSuchAccountException(customerAccount.getOperatorId()));

        TransferRequest transferRequest = TransferRequest.builder()
                .withId(TransferIds.reversalOf(sagaId))
                .withJurisdiction(customerAccount.getJurisdiction())
                .withTransactionType("bet-wager-reversal")
                .withBookingDate(LocalDate.now(clock))
                .withTransferDate(LocalDate.now(clock))
                .addLeg()
                .withId(customerAccount.getId())
                .withAmount(placement.getStake())
                .withNote("Bet wager reversal")
                .then()
                .addLeg()
                .withId(operatorAccount.getId())
                .withAmount(placement.getStake().negate())
                .withNote("Bet wager reversal for " + customerAccount.getName())
                .then()
                .build();

        transferService.submitTransferRequest(transferRequest);

        placement.setStatusDetail("Bet wager reversed");
        logger.warn("Bet placement reversal: {}", placement);

        return placement;
    }

    private BetPlacementJourney replay(BetPlacementJourney placement, SagaStep step) {
        placement.setOrigin("wallet-service");
        if (step.state() == SagaStep.State.COMPENSATED) {
            placement.setStatus(Status.REJECTED);
            placement.setStatusDetail("Ignored: already compensated");
            logger.info("Bet placement request ignored, step already compensated: {}", placement);
            return placement;
        }
        placement.setStatus(step.outcome());
        placement.setStatusDetail("Replayed: " + step.outcome());
        logger.debug("Bet placement request redelivered, replying with the recorded outcome {}: {}",
                step.outcome(), placement);
        return placement;
    }

    private BetPlacementJourney complete(BetPlacementJourney placement) {
        sagaStepRepository.complete(placement.getEntityId(), WAGER_STEP, placement.getStatus());
        return placement;
    }

    /**
     * Pays out a winning bet, once per settlement id. A payout already booked under the settlement id
     * is confirmed again from the ledger, before and without looking at the accounts: a booked payout
     * is a fulfilled obligation, whatever has happened to the accounts since. An unknown customer or
     * operator account of a payout not yet booked gets a REJECTED reply instead of an exception: the
     * coordinator abandons the payout, and the listener's partition is never blocked by retries. That
     * rejection isn't recorded, so a later delivery pays once the accounts exist.
     * <p>
     * The ledger lookup only answers redeliveries; concurrent deliveries are kept to one booking by the
     * transfer service's conditional insert (and SERIALIZABLE), not by this check.
     */
    @TransactionBoundary
    @OutboxOperation(aggregateType = "settlement")
    public BetSettlementJourney transferPayout(BetSettlementJourney settlement) {
        settlement.setOrigin("wallet-service");

        // Strictly positive: a zero payout moves nothing (Money.isPositive() means >= 0)
        if (settlement.getPayout().getAmount().signum() > 0) {
            Optional<Transaction> booked = transferService.findTransaction(settlement.getEventId());
            if (booked.isPresent()) {
                return confirmBookedPayout(settlement, booked.get());
            }

            Optional<CustomerAccount> optionalCustomer = accountService
                    .findCustomerAccountByForeignId(settlement.getCustomerId());
            Optional<OperatorAccount> optionalOperator = optionalCustomer
                    .flatMap(c -> accountService.findOperatorAccountById(c.getOperatorId()));
            if (optionalOperator.isEmpty()) {
                settlement.setStatus(Status.REJECTED);
                settlement.setStatusDetail(optionalCustomer.isEmpty()
                        ? "No such customer account: " + settlement.getCustomerId()
                        : "No such operator account: " + optionalCustomer.get().getOperatorId());
                logger.warn("Bet payout rejected: {}", settlement);
                return settlement;
            }
            CustomerAccount customerAccount = optionalCustomer.get();
            OperatorAccount operatorAccount = optionalOperator.get();

            TransferRequest transferRequest = TransferRequest.builder()
                    .withId(settlement.getEventId())
                    .withJurisdiction(customerAccount.getJurisdiction())
                    .withTransactionType(PAYOUT_TRANSACTION_TYPE)
                    .withBookingDate(LocalDate.now(clock))
                    .withTransferDate(LocalDate.now(clock))
                    .addLeg()
                    .withId(customerAccount.getId())
                    .withAmount(settlement.getPayout())
                    .withNote("Bet wager payout from " + operatorAccount.getName())
                    .then()
                    .addLeg()
                    .withId(operatorAccount.getId())
                    .withAmount(settlement.getPayout().negate())
                    .withNote("Bet win payout to " + customerAccount.getName())
                    .then()
                    .build();

            transferService.submitTransferRequest(transferRequest);

            settlement.setStatusDetail("Bet payout approved");
            logger.info("Bet payout approved: {}", settlement);
        } else {
            settlement.setStatusDetail("No bet payout");
            logger.info("Bet payout approved (no payout): {}", settlement);
        }

        settlement.setStatus(Status.APPROVED);
        settlement.setOrigin("wallet-service");

        return settlement;
    }

    /**
     * A redelivered payout request: the same reply as the first confirmation, with nothing booked. The
     * settlement id is derived for payouts only (SagaIds.settlementIdOf), so a transaction of another
     * type under it would be a ledger inconsistency; it fails the delivery (and dead-letters it) rather
     * than confirm or reject a payout on its strength.
     */
    private BetSettlementJourney confirmBookedPayout(BetSettlementJourney settlement, Transaction booked) {
        if (!PAYOUT_TRANSACTION_TYPE.equals(booked.getTransactionType())) {
            throw new IllegalStateException("Transaction %s is a %s, not a payout: %s"
                    .formatted(booked.getId(), booked.getTransactionType(), settlement));
        }
        settlement.setStatus(Status.APPROVED);
        settlement.setStatusDetail("Bet payout approved");
        logger.info("Bet payout already booked, confirmed again without booking (transaction {}): {}",
                booked.getId(), settlement);
        return settlement;
    }
}
