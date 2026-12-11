package se.cloudneutral.betting.wallet.saga;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.BetSettlementJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.MutableClock;
import se.cloudneutral.betting.wallet.domain.CustomerAccount;
import se.cloudneutral.betting.wallet.domain.OperatorAccount;
import se.cloudneutral.betting.wallet.domain.Transaction;
import se.cloudneutral.betting.wallet.repository.SagaStep;
import se.cloudneutral.betting.wallet.repository.SagaStepRepository;
import se.cloudneutral.betting.wallet.service.AccountService;
import se.cloudneutral.betting.wallet.service.TransferIds;
import se.cloudneutral.betting.wallet.service.TransferRequest;
import se.cloudneutral.betting.wallet.service.TransferService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
class BettingProcessorTest {
    private static final Jurisdiction JURISDICTION = Jurisdiction.values()[0];

    private static final UUID CUSTOMER_FOREIGN_ID = UUID.randomUUID();

    @Mock
    private AccountService accountService;

    @Mock
    private TransferService transferService;

    @Mock
    private SagaStepRepository sagaStepRepository;

    private final MutableClock clock = MutableClock.startingAt(Instant.parse("2026-03-15T23:30:00Z"));

    private BettingProcessor processor;

    private OperatorAccount operator;

    @BeforeEach
    void setUp() {
        processor = new BettingProcessor(accountService, transferService, sagaStepRepository, clock);
        lenient().when(sagaStepRepository.claim(any(), any())).thenReturn(true);
        lenient().when(sagaStepRepository.insertCompensated(any(), any())).thenReturn(true);
        operator = OperatorAccount.builder().withId(UUID.randomUUID()).withName("op")
                .withJurisdiction(JURISDICTION).withBalance(usd("0.00")).withAllowNegative(true).build();
        lenient().when(accountService.findOperatorAccountById(operator.getId())).thenReturn(Optional.of(operator));
    }

    private static Money usd(String amount) {
        return Money.of(amount, Money.USD);
    }

    private CustomerAccount givenCustomerAccount(String balance) {
        CustomerAccount account = CustomerAccount.builder().withId(UUID.randomUUID()).withName("alice")
                .withForeignId(CUSTOMER_FOREIGN_ID).withOperatorId(operator.getId())
                .withJurisdiction(JURISDICTION).withBalance(usd(balance)).withAllowNegative(false).build();
        lenient().when(accountService.findCustomerAccountByForeignId(CUSTOMER_FOREIGN_ID))
                .thenReturn(Optional.of(account));
        return account;
    }

    private static BetPlacementJourney placement(String stake, Status status, String origin) {
        BetPlacementJourney placement = new BetPlacementJourney();
        placement.setEventId(UUID.randomUUID());
        placement.setEntityId(placement.getEventId());
        placement.setCustomerId(CUSTOMER_FOREIGN_ID);
        placement.setStake(usd(stake));
        placement.setStatus(status);
        placement.setOrigin(origin);
        return placement;
    }

    private static BetSettlementJourney settlement(String payout) {
        BetSettlementJourney settlement = new BetSettlementJourney();
        settlement.setEventId(UUID.randomUUID());
        settlement.setEntityId(UUID.randomUUID());
        settlement.setCustomerId(CUSTOMER_FOREIGN_ID);
        settlement.setPayout(usd(payout));
        settlement.setStatus(Status.PENDING);
        return settlement;
    }

    private TransferRequest submittedTransfer() {
        ArgumentCaptor<TransferRequest> captor = ArgumentCaptor.forClass(TransferRequest.class);
        verify(transferService).submitTransferRequest(captor.capture());
        return captor.getValue();
    }

    private static Map<UUID, Money> legs(TransferRequest request) {
        return request.getAccountLegs().stream()
                .collect(Collectors.toMap(TransferRequest.AccountLeg::getId, TransferRequest.AccountLeg::getAmount));
    }

    // --- placeWager

    @Test
    void placeWagerWithoutCustomerAccountIsRejected() {
        when(accountService.findCustomerAccountByForeignId(any())).thenReturn(Optional.empty());

        BetPlacementJourney result = processor.placeWager(placement("10.00", Status.PENDING, "betting-wagering"));

        assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(result.getOrigin()).isEqualTo("wallet-service");
        assertThat(result.getStatusDetail()).startsWith("No such customer account");
        verify(transferService, never()).submitTransferRequest(any());
    }

    @Test
    void placeWagerWithInsufficientFundsIsRejected() {
        givenCustomerAccount("9.99");

        BetPlacementJourney result = processor.placeWager(placement("10.00", Status.PENDING, "betting-wagering"));

        assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(result.getStatusDetail()).startsWith("Insufficient funds");
        assertThat(result.getJurisdiction()).isEqualTo(JURISDICTION);
        verify(transferService, never()).submitTransferRequest(any());
    }

    @Test
    void placeWagerDebitsCustomerAndCreditsOperator() {
        CustomerAccount customer = givenCustomerAccount("10.00"); // exactly the stake
        BetPlacementJourney placement = placement("10.00", Status.PENDING, "betting-wagering");

        BetPlacementJourney result = processor.placeWager(placement);

        assertThat(result.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(result.getOrigin()).isEqualTo("wallet-service");
        assertThat(result.getJurisdiction()).isEqualTo(JURISDICTION);

        TransferRequest transfer = submittedTransfer();
        assertThat(transfer.getId()).isEqualTo(placement.getEventId());
        assertThat(transfer.getTransactionType()).isEqualTo("bet-wager");
        assertThat(transfer.getBookingDate()).isEqualTo(LocalDate.of(2026, 3, 15)); // from the injected clock (UTC)
        assertThat(transfer.getTransferDate()).isEqualTo(LocalDate.of(2026, 3, 15));
        assertThat(legs(transfer)).containsExactlyInAnyOrderEntriesOf(Map.of(
                customer.getId(), usd("-10.00"),
                operator.getId(), usd("10.00")));
    }

    @Test
    void placeWagerWithMissingOperatorIsRejectedWithoutException() {
        // An exception would be retried by the listener and block the partition
        givenCustomerAccount("100.00");
        when(accountService.findOperatorAccountById(operator.getId())).thenReturn(Optional.empty());

        BetPlacementJourney result = processor.placeWager(placement("10.00", Status.PENDING, "betting-wagering"));

        assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(result.getStatusDetail()).startsWith("No such operator account");
        verify(transferService, never()).submitTransferRequest(any());
    }

    @Test
    void payoutForAnUnknownCustomerIsRejectedWithoutException() {
        when(accountService.findCustomerAccountByForeignId(CUSTOMER_FOREIGN_ID)).thenReturn(Optional.empty());

        BetSettlementJourney result = processor.transferPayout(settlement("30.00"));

        assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(result.getStatusDetail()).startsWith("No such customer account");
        assertThat(result.getOrigin()).isEqualTo("wallet-service");
        verify(transferService, never()).submitTransferRequest(any());
    }

    @Test
    void payoutWithAMissingOperatorIsRejectedWithoutException() {
        givenCustomerAccount("0.00");
        when(accountService.findOperatorAccountById(operator.getId())).thenReturn(Optional.empty());

        BetSettlementJourney result = processor.transferPayout(settlement("30.00"));

        assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(result.getStatusDetail()).startsWith("No such operator account");
        verify(transferService, never()).submitTransferRequest(any());
    }

    // --- cancelWager

    @Test
    void cancelWagerReversesABookedWager() {
        CustomerAccount customer = givenCustomerAccount("90.00");
        BetPlacementJourney rollback = placement("10.00", Status.ROLLBACK, "customer-service");
        when(transferService.isBooked(rollback.getEntityId())).thenReturn(true);

        BetPlacementJourney result = processor.cancelWager(rollback);

        TransferRequest reversal = submittedTransfer();
        assertThat(reversal.getTransactionType()).isEqualTo("bet-wager-reversal");
        assertThat(legs(reversal)).containsExactlyInAnyOrderEntriesOf(Map.of(
                customer.getId(), usd("10.00"),
                operator.getId(), usd("-10.00")));
        assertThat(result.getStatusDetail()).isEqualTo("Bet wager reversed");
        assertThat(result.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(result.getOrigin()).isEqualTo("wallet-service");
    }

    @Test
    void rollbackWithNoPriorWagerBooksNothing() {
        // With the reaper, a ROLLBACK can reach the wallet before or without its wager
        BetPlacementJourney rollback = placement("10.00", Status.ROLLBACK, "betting-wagering");
        when(transferService.isBooked(rollback.getEntityId())).thenReturn(false);

        BetPlacementJourney result = processor.cancelWager(rollback);

        verify(transferService, never()).submitTransferRequest(any());
        verifyNoInteractions(accountService);
        assertThat(result.getStatusDetail()).isEqualTo("Bet wager not reversed (no wager booked)");
    }

    @Test
    void cancelWagerUsesADistinctDeterministicReversalId() {
        givenCustomerAccount("90.00");
        BetPlacementJourney rollback = placement("10.00", Status.ROLLBACK, "customer-service");
        when(transferService.isBooked(rollback.getEntityId())).thenReturn(true);

        processor.cancelWager(rollback);
        processor.cancelWager(copyOf(rollback)); // redelivery: a freshly deserialized event

        // The wager was booked under the saga id (entityId); the reversal must use a different id,
        // and the same one on every delivery.
        ArgumentCaptor<TransferRequest> captor = ArgumentCaptor.forClass(TransferRequest.class);
        verify(transferService, times(2)).submitTransferRequest(captor.capture());
        UUID first = captor.getAllValues().get(0).getId();
        UUID second = captor.getAllValues().get(1).getId();
        assertThat(first).isNotEqualTo(rollback.getEntityId());
        assertThat(second).isEqualTo(first);
    }

    private static BetPlacementJourney copyOf(BetPlacementJourney original) {
        BetPlacementJourney copy = placement(original.getStake().getAmount().toPlainString(),
                original.getStatus(), "customer-service");
        copy.setEventId(original.getEventId());
        copy.setEntityId(original.getEntityId());
        return copy;
    }

    // --- transferPayout

    @Test
    void transferPayoutOnWinCreditsCustomer() {
        CustomerAccount customer = givenCustomerAccount("0.00");
        BetSettlementJourney settlement = settlement("31.00");

        BetSettlementJourney result = processor.transferPayout(settlement);

        TransferRequest payout = submittedTransfer();
        assertThat(payout.getId()).isEqualTo(settlement.getEventId());
        assertThat(payout.getTransactionType()).isEqualTo("bet-wager-payout");
        assertThat(legs(payout)).containsExactlyInAnyOrderEntriesOf(Map.of(
                customer.getId(), usd("31.00"),
                operator.getId(), usd("-31.00")));
        assertThat(result.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(result.getStatusDetail()).isEqualTo("Bet payout approved");
        assertThat(result.getOrigin()).isEqualTo("wallet-service");
    }

    @Test
    void transferPayoutOnLoseMovesNothing() {
        // BetSettlementService sends payout = -stake for a loss
        BetSettlementJourney result = processor.transferPayout(settlement("-10.00"));

        verify(transferService, never()).submitTransferRequest(any());
        assertThat(result.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(result.getStatusDetail()).isEqualTo("No bet payout");
    }

    private void givenBooked(UUID transactionId, String transactionType) {
        when(transferService.findTransaction(transactionId)).thenReturn(Optional.of(Transaction.builder()
                .withId(transactionId).withJurisdiction(JURISDICTION).withTransferType(transactionType)
                .withBookingDate(LocalDate.now(clock)).withTransferDate(LocalDate.now(clock)).build()));
    }

    @Test
    void bookedPayoutIsConfirmedAgainWithoutLookingAtTheAccounts() {
        // Through the supported operations both accounts of a booked payout always exist (foreign keys),
        // so this is shown with mocks: the confirmation must not depend on finding them again
        BetSettlementJourney settlement = settlement("30.00");
        givenBooked(settlement.getEventId(), "bet-wager-payout");

        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        Logger logger = (Logger) LoggerFactory.getLogger(BettingProcessor.class);
        logs.start();
        logger.addAppender(logs);
        BetSettlementJourney result;
        try {
            result = processor.transferPayout(settlement);
        } finally {
            logger.detachAppender(logs);
        }

        verifyNoInteractions(accountService);
        verify(transferService, never()).submitTransferRequest(any());
        // The same reply as the first confirmation (the outbox row is rewritten with the same payload)
        assertThat(result.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(result.getStatusDetail()).isEqualTo("Bet payout approved");
        assertThat(result.getOrigin()).isEqualTo("wallet-service");
        assertThat(logs.list).anySatisfy(event -> {
            assertThat(event.getFormattedMessage()).startsWith("Bet payout already booked, confirmed again");
            assertThat(event.getFormattedMessage()).contains(settlement.getEventId().toString());
        });
    }

    @Test
    void transactionOfAnotherTypeUnderThePayoutIdIsNotTakenForThePayout() {
        // Ids are derived per transaction type, so this can't happen through the application; if it did,
        // neither a confirmation nor a rejection would be true
        BetSettlementJourney settlement = settlement("30.00");
        givenBooked(settlement.getEventId(), "bet-wager");

        assertThatThrownBy(() -> processor.transferPayout(settlement))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bet-wager");
        verify(transferService, never()).submitTransferRequest(any());
    }

    @Test
    void unbookedPayoutWithAMissingAccountIsStillRejected() {
        BetSettlementJourney settlement = settlement("30.00");
        when(transferService.findTransaction(settlement.getEventId())).thenReturn(Optional.empty());
        when(accountService.findCustomerAccountByForeignId(CUSTOMER_FOREIGN_ID)).thenReturn(Optional.empty());

        BetSettlementJourney result = processor.transferPayout(settlement);

        assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(result.getStatusDetail()).startsWith("No such customer account");
        verify(transferService, never()).submitTransferRequest(any());
    }

    @Test
    void transferPayoutOfZeroMovesNothing() {
        // Used to pass isPositive() (>= 0) and submit a zero-amount transfer, which the transfer
        // service now rejects; a zero payout is approved with no transfer
        BetSettlementJourney result = processor.transferPayout(settlement("0.00"));

        verify(transferService, never()).submitTransferRequest(any());
        assertThat(result.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(result.getStatusDetail()).isEqualTo("No bet payout");
    }

    @Test
    void placeWagerWithNonPositiveStakeIsRejectedWithoutException() {
        for (String stake : new String[] {"0.00", "-5.00"}) {
            BetPlacementJourney result = processor.placeWager(placement(stake, Status.PENDING, "betting-wagering"));

            assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
            assertThat(result.getOrigin()).isEqualTo("wallet-service");
            assertThat(result.getStatusDetail()).startsWith("Invalid stake");
        }
        BetPlacementJourney noStake = placement("1.00", Status.PENDING, "betting-wagering");
        noStake.setStake(null);
        assertThat(processor.placeWager(noStake).getStatus()).isEqualTo(Status.REJECTED);

        verify(transferService, never()).submitTransferRequest(any());
        verify(accountService, never()).findCustomerAccountByForeignId(any());
    }

    // --- saga_step: the outcome is decided once, before any funds check

    @Test
    void redeliveredWagerRepliesWithTheRecordedOutcomeWithoutCheckingFunds() {
        BetPlacementJourney placement = placement("5.00", Status.PENDING, "betting-wagering");
        when(sagaStepRepository.claim(placement.getEntityId(), "placement.wager")).thenReturn(false);
        when(sagaStepRepository.findForUpdate(placement.getEntityId(), "placement.wager")).thenReturn(Optional.of(
                new SagaStep(placement.getEntityId(), "placement.wager", SagaStep.State.DONE, Status.APPROVED)));

        BetPlacementJourney reply = processor.placeWager(placement);

        assertThat(reply.getStatus()).isEqualTo(Status.APPROVED);
        verifyNoInteractions(accountService, transferService);
    }

    @Test
    void wagerAfterItsCompensationIsIgnored() {
        BetPlacementJourney placement = placement("5.00", Status.PENDING, "betting-wagering");
        when(sagaStepRepository.claim(placement.getEntityId(), "placement.wager")).thenReturn(false);
        when(sagaStepRepository.findForUpdate(placement.getEntityId(), "placement.wager")).thenReturn(Optional.of(
                new SagaStep(placement.getEntityId(), "placement.wager", SagaStep.State.COMPENSATED, null)));

        BetPlacementJourney reply = processor.placeWager(placement);

        assertThat(reply.getStatus()).isEqualTo(Status.REJECTED);
        verifyNoInteractions(accountService, transferService);
    }

    @Test
    void freshClaimOfABookedWagerIsApprovedFromTheLedgerWithoutCheckingFunds() {
        givenCustomerAccount("0.00");
        BetPlacementJourney placement = placement("5.00", Status.PENDING, "betting-wagering");
        when(transferService.isBooked(placement.getEntityId())).thenReturn(true);

        BetPlacementJourney reply = processor.placeWager(placement);

        assertThat(reply.getStatus()).isEqualTo(Status.APPROVED);
        verify(sagaStepRepository).complete(placement.getEntityId(), "placement.wager", Status.APPROVED);
        verify(accountService, never()).findCustomerAccountByForeignId(any());
        verify(transferService, never()).submitTransferRequest(any());
    }

    @Test
    void rejectionIsRecorded() {
        givenCustomerAccount("1.00");
        BetPlacementJourney placement = placement("5.00", Status.PENDING, "betting-wagering");

        assertThat(processor.placeWager(placement).getStatus()).isEqualTo(Status.REJECTED);

        verify(sagaStepRepository).complete(placement.getEntityId(), "placement.wager", Status.REJECTED);
    }

    @Test
    void secondRollbackChangesNothing() {
        BetPlacementJourney rollback = placement("5.00", Status.ROLLBACK, "betting-wagering");
        when(sagaStepRepository.insertCompensated(rollback.getEntityId(), "placement.wager")).thenReturn(false);
        when(sagaStepRepository.findForUpdate(rollback.getEntityId(), "placement.wager")).thenReturn(Optional.of(
                new SagaStep(rollback.getEntityId(), "placement.wager", SagaStep.State.COMPENSATED, Status.APPROVED)));

        processor.cancelWager(rollback);

        verify(sagaStepRepository, never()).markCompensated(any(), any());
        verifyNoInteractions(transferService);
    }

    @Test
    void rollbackOfARecordedStepMarksItCompensatedAndReversesFromTheLedger() {
        givenCustomerAccount("45.00");
        BetPlacementJourney rollback = placement("5.00", Status.ROLLBACK, "betting-wagering");
        when(sagaStepRepository.insertCompensated(rollback.getEntityId(), "placement.wager")).thenReturn(false);
        when(sagaStepRepository.findForUpdate(rollback.getEntityId(), "placement.wager")).thenReturn(Optional.of(
                new SagaStep(rollback.getEntityId(), "placement.wager", SagaStep.State.DONE, Status.APPROVED)));
        when(transferService.isBooked(rollback.getEntityId())).thenReturn(true);

        processor.cancelWager(rollback);

        verify(sagaStepRepository).markCompensated(rollback.getEntityId(), "placement.wager");
        assertThat(submittedTransfer().getId()).isEqualTo(TransferIds.reversalOf(rollback.getEntityId()));
    }
}
