package se.cloudneutral.betting.wallet.saga;

import java.time.Instant;
import java.util.List;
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
import org.springframework.test.util.ReflectionTestUtils;

import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.MutableClock;
import se.cloudneutral.betting.wallet.domain.AccountType;
import se.cloudneutral.betting.wallet.domain.CustomerAccount;
import se.cloudneutral.betting.wallet.domain.OperatorAccount;
import se.cloudneutral.betting.wallet.repository.SagaStep;
import se.cloudneutral.betting.wallet.repository.SagaStepRepository;
import se.cloudneutral.betting.wallet.service.AccountService;
import se.cloudneutral.betting.wallet.service.TransferRequest;
import se.cloudneutral.betting.wallet.service.TransferService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
class RegistrationProcessorTest {
    private static final Jurisdiction JURISDICTION = Jurisdiction.values()[0];

    private static final Money BONUS = Money.of("250.00", Money.USD);

    @Mock
    private AccountService accountService;

    @Mock
    private TransferService transferService;

    @Mock
    private SagaStepRepository sagaStepRepository;

    private RegistrationProcessor processor;

    private OperatorAccount operator;

    @BeforeEach
    void setUp() {
        processor = new RegistrationProcessor(accountService, transferService, sagaStepRepository,
                MutableClock.startingAt(Instant.parse("2026-01-01T00:00:00Z")));
        lenient().when(sagaStepRepository.claim(any(), any())).thenReturn(true);
        lenient().when(sagaStepRepository.insertCompensated(any(), any())).thenReturn(true);
        operator = OperatorAccount.builder().withId(UUID.randomUUID()).withName("op")
                .withJurisdiction(JURISDICTION).withBalance(Money.of("0.00", Money.USD)).withAllowNegative(true)
                .build();
        lenient().when(accountService.createCustomerAccount(any()))
                .thenAnswer(invocation -> withId(invocation.getArgument(0)));
        lenient().when(accountService.createOperatorAccount(any()))
                .thenAnswer(invocation -> withId(invocation.getArgument(0)));
    }

    private static <T> T withId(T account) {
        ReflectionTestUtils.setField(account, "id", UUID.randomUUID());
        return account;
    }

    private static RegistrationJourney registration(Status status, UUID operatorId) {
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEntityId(UUID.randomUUID()); // the customer id in the customer service, also the saga id
        journey.setEventId(journey.getEntityId()); // as RegistrationService.toRegistration sets it
        journey.setName("alice");
        journey.setJurisdiction(JURISDICTION);
        journey.setOperatorId(operatorId);
        journey.setStatus(status);
        return journey;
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

    private CustomerAccount createdCustomerAccount() {
        ArgumentCaptor<CustomerAccount> captor = ArgumentCaptor.forClass(CustomerAccount.class);
        verify(accountService).createCustomerAccount(captor.capture());
        return captor.getValue();
    }

    @Test
    void createAccountsWithKnownOperatorGrantsWelcomeBonus() {
        when(accountService.findOperatorAccountById(operator.getId())).thenReturn(Optional.of(operator));
        RegistrationJourney journey = registration(Status.PENDING, operator.getId());

        RegistrationJourney result = processor.createAccounts(journey);

        CustomerAccount customer = createdCustomerAccount();
        assertThat(customer.getForeignId()).isEqualTo(journey.getEntityId());
        assertThat(customer.getOperatorId()).isEqualTo(operator.getId());
        assertThat(customer.getAllowNegative()).isZero();
        assertThat(customer.getBalance()).isEqualTo(Money.of("0.00", Money.USD));

        TransferRequest bonus = submittedTransfer();
        assertThat(bonus.getId()).isEqualTo(journey.getEntityId());
        assertThat(bonus.getTransactionType()).isEqualTo("welcome-bonus");
        assertThat(legs(bonus)).containsExactlyInAnyOrderEntriesOf(Map.of(
                customer.getId(), BONUS,
                operator.getId(), BONUS.negate()));

        assertThat(result.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(result.getOperatorId()).isEqualTo(operator.getId());
        assertThat(result.getOrigin()).isEqualTo("wallet-service");
        verify(accountService, never()).findOperatorAccountsByJurisdiction(any());
    }

    @Test
    void createAccountsFallsBackToFirstOperatorInJurisdiction() {
        when(accountService.findOperatorAccountsByJurisdiction(JURISDICTION)).thenReturn(List.of(operator));

        RegistrationJourney result = processor.createAccounts(registration(Status.PENDING, null));

        assertThat(result.getOperatorId()).isEqualTo(operator.getId());
        verify(accountService, never()).createOperatorAccount(any());
    }

    @Test
    void createAccountsCreatesImplicitOperatorWhenNoneExists() {
        when(accountService.findOperatorAccountsByJurisdiction(JURISDICTION)).thenReturn(List.of());

        RegistrationJourney result = processor.createAccounts(registration(Status.PENDING, null));

        ArgumentCaptor<OperatorAccount> captor = ArgumentCaptor.forClass(OperatorAccount.class);
        verify(accountService).createOperatorAccount(captor.capture());
        OperatorAccount created = captor.getValue();
        assertThat(created.getName()).isEqualTo("operator-implicit-" + JURISDICTION);
        assertThat(created.getAllowNegative()).isEqualTo(1);
        assertThat(result.getOperatorId()).isEqualTo(created.getId());
    }

    @Test
    void accountTypesMatchTheReadme() {
        // README: operators have EXPENSE accounts, customers LIABILITY accounts (the code used to swap them)
        when(accountService.findOperatorAccountsByJurisdiction(JURISDICTION)).thenReturn(List.of());

        processor.createAccounts(registration(Status.PENDING, null));

        ArgumentCaptor<OperatorAccount> operatorCaptor = ArgumentCaptor.forClass(OperatorAccount.class);
        verify(accountService).createOperatorAccount(operatorCaptor.capture());
        assertThat(ReflectionTestUtils.getField(operatorCaptor.getValue(), "accountType")).isEqualTo(
                AccountType.EXPENSE);
        assertThat(ReflectionTestUtils.getField(createdCustomerAccount(), "accountType")).isEqualTo(
                AccountType.LIABILITY);
    }

    private CustomerAccount givenBonusBookedFor(RegistrationJourney rollback) {
        CustomerAccount customer = CustomerAccount.builder().withId(UUID.randomUUID()).withName("alice")
                .withOperatorId(operator.getId())
                .withJurisdiction(JURISDICTION).withBalance(BONUS).withAllowNegative(false).build();
        when(transferService.isBooked(rollback.getEntityId())).thenReturn(true);
        when(accountService.findCustomerAccountByForeignId(rollback.getEntityId())).thenReturn(Optional.of(customer));
        when(accountService.findOperatorAccountById(operator.getId())).thenReturn(Optional.of(operator));
        return customer;
    }

    @Test
    void reverseAccountsRevertsTheWelcomeBonus() {
        RegistrationJourney rollback = registration(Status.ROLLBACK, operator.getId());
        CustomerAccount customer = givenBonusBookedFor(rollback);

        processor.reverseAccounts(rollback);

        TransferRequest reversal = submittedTransfer();
        assertThat(reversal.getTransactionType()).isEqualTo("welcome-bonus-reversal");
        assertThat(legs(reversal)).containsExactlyInAnyOrderEntriesOf(Map.of(
                customer.getId(), BONUS.negate(),
                operator.getId(), BONUS));
    }

    @Test
    void reverseAccountsWithNoBonusBookedDoesNothing() {
        // A rollback decided by the reaper can arrive before or without the accounts, and without an operator id
        RegistrationJourney rollback = registration(Status.ROLLBACK, null);
        when(transferService.isBooked(rollback.getEntityId())).thenReturn(false);

        processor.reverseAccounts(rollback);

        verify(transferService, never()).submitTransferRequest(any());
        verifyNoInteractions(accountService);
    }

    @Test
    void reverseAccountsTakesTheOperatorFromTheAccount() {
        RegistrationJourney rollback = registration(Status.ROLLBACK, null);
        CustomerAccount customer = givenBonusBookedFor(rollback);

        processor.reverseAccounts(rollback);

        assertThat(legs(submittedTransfer())).containsExactlyInAnyOrderEntriesOf(Map.of(
                customer.getId(), BONUS.negate(),
                operator.getId(), BONUS));
    }

    @Test
    void reverseAccountsUsesADistinctDeterministicReversalId() {
        RegistrationJourney rollback = registration(Status.ROLLBACK, operator.getId());
        givenBonusBookedFor(rollback);

        processor.reverseAccounts(rollback);
        processor.reverseAccounts(rollback); // redelivery

        // The bonus was booked under the saga id (entityId); the reversal must use a different id,
        // and the same one on every delivery.
        ArgumentCaptor<TransferRequest> captor = ArgumentCaptor.forClass(TransferRequest.class);
        verify(transferService, times(2)).submitTransferRequest(captor.capture());
        assertThat(captor.getAllValues().get(0).getId()).isNotEqualTo(rollback.getEntityId());
        assertThat(captor.getAllValues().get(1).getId()).isEqualTo(captor.getAllValues().get(0).getId());
    }

    // --- saga_step: the outcome is decided once

    private static RegistrationJourney pendingRegistration() {
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEventId(UUID.randomUUID());
        journey.setEntityId(journey.getEventId());
        journey.setName("bob");
        journey.setJurisdiction(JURISDICTION);
        journey.setStatus(Status.PENDING);
        return journey;
    }

    private CustomerAccount existingAccount(UUID customerId) {
        CustomerAccount account = CustomerAccount.builder().withId(UUID.randomUUID()).withName("bob")
                .withForeignId(customerId).withOperatorId(operator.getId()).withJurisdiction(JURISDICTION)
                .withBalance(BONUS).withAllowNegative(false).build();
        when(accountService.findCustomerAccountByForeignId(customerId)).thenReturn(Optional.of(account));
        return account;
    }

    @Test
    void redeliveredRegistrationRepliesWithTheRecordedApprovalAndTheOperator() {
        RegistrationJourney registration = pendingRegistration();
        existingAccount(registration.getEntityId());
        when(sagaStepRepository.claim(registration.getEntityId(), "registration.accounts")).thenReturn(false);
        when(sagaStepRepository.findForUpdate(registration.getEntityId(), "registration.accounts")).thenReturn(
                Optional.of(
                        new SagaStep(registration.getEntityId(), "registration.accounts", SagaStep.State.DONE,
                                Status.APPROVED)));

        RegistrationJourney reply = processor.createAccounts(registration);

        assertThat(reply.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(reply.getOperatorId()).isEqualTo(operator.getId());
        verify(accountService, never()).createCustomerAccount(any());
        verifyNoInteractions(transferService);
    }

    @Test
    void registrationAfterItsCompensationIsIgnored() {
        RegistrationJourney registration = pendingRegistration();
        when(sagaStepRepository.claim(registration.getEntityId(), "registration.accounts")).thenReturn(false);
        when(sagaStepRepository.findForUpdate(registration.getEntityId(), "registration.accounts")).thenReturn(
                Optional.of(
                        new SagaStep(registration.getEntityId(), "registration.accounts", SagaStep.State.COMPENSATED,
                                null)));

        RegistrationJourney reply = processor.createAccounts(registration);

        assertThat(reply.getStatus()).isEqualTo(Status.REJECTED);
        verify(accountService, never()).createCustomerAccount(any());
        verifyNoInteractions(transferService);
    }

    @Test
    void freshClaimOfABookedBonusIsApprovedFromTheLedger() {
        RegistrationJourney registration = pendingRegistration();
        existingAccount(registration.getEntityId());
        when(transferService.isBooked(registration.getEntityId())).thenReturn(true);

        RegistrationJourney reply = processor.createAccounts(registration);

        assertThat(reply.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(reply.getOperatorId()).isEqualTo(operator.getId());
        verify(sagaStepRepository).complete(registration.getEntityId(), "registration.accounts", Status.APPROVED);
        verify(accountService, never()).createCustomerAccount(any());
        verify(transferService, never()).submitTransferRequest(any());
    }
}
