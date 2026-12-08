package se.cloudneutral.betting.wallet.saga;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.OutboxOperation;
import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.core.util.RandomData;
import se.cloudneutral.betting.wallet.domain.AccountType;
import se.cloudneutral.betting.wallet.domain.CustomerAccount;
import se.cloudneutral.betting.wallet.domain.OperatorAccount;
import se.cloudneutral.betting.wallet.repository.SagaStep;
import se.cloudneutral.betting.wallet.repository.SagaStepRepository;
import se.cloudneutral.betting.wallet.service.AccountService;
import se.cloudneutral.betting.wallet.service.NoSuchAccountException;
import se.cloudneutral.betting.wallet.service.TransferIds;
import se.cloudneutral.betting.wallet.service.TransferRequest;
import se.cloudneutral.betting.wallet.service.TransferService;

@Service
public class RegistrationProcessor {
    public static final String ACCOUNTS_STEP = "registration.accounts";

    private static final Money WELCOME_BONUS = Money.of("250.00", Money.USD);

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final AccountService accountService;

    private final TransferService transferService;

    private final SagaStepRepository sagaStepRepository;

    private final Clock clock;

    public RegistrationProcessor(AccountService accountService, TransferService transferService,
                                 SagaStepRepository sagaStepRepository, Clock clock) {
        this.accountService = accountService;
        this.transferService = transferService;
        this.sagaStepRepository = sagaStepRepository;
        this.clock = clock;
    }

    /**
     * Forward step of the registration journey (PENDING): creates the customer account and grants the
     * welcome bonus by debiting the operator account. The outcome is decided once and recorded in
     * {@code saga_step} in the same transaction: a redelivery replies with the recorded outcome, and a
     * request arriving after its compensation is ignored (REJECTED). A fresh claim whose bonus is
     * already booked (its APPROVED record expired) is approved from the ledger. Every delivery gets a
     * reply.
     *
     * @param registrationJourney the customer in pending state
     */
    @TransactionBoundary
    @OutboxOperation(aggregateType = "registration")
    public RegistrationJourney createAccounts(RegistrationJourney registrationJourney) {
        UUID sagaId = registrationJourney.getEntityId();
        registrationJourney.setOrigin("wallet-service");

        if (!sagaStepRepository.claim(sagaId, ACCOUNTS_STEP)) {
            SagaStep step = sagaStepRepository.findForUpdate(sagaId, ACCOUNTS_STEP)
                    .orElseThrow(() -> new IllegalStateException("saga_step vanished: " + sagaId));
            return replay(registrationJourney, step);
        }

        if (transferService.isBooked(sagaId)) {
            withOperatorOfAccount(registrationJourney);
            registrationJourney.setStatus(Status.APPROVED);
            registrationJourney.setStatusDetail("Welcome bonus already granted");
            logger.info("Registration approved from the ledger (welcome bonus already booked): {}",
                    registrationJourney);
            return complete(registrationJourney);
        }

        Optional<OperatorAccount> optional = Objects.nonNull(registrationJourney.getOperatorId())
                ? accountService.findOperatorAccountById(registrationJourney.getOperatorId())
                : Optional.empty();

        if (optional.isEmpty()) {
            // Lookup first operator by jurisdiction
            List<OperatorAccount> accounts = accountService.findOperatorAccountsByJurisdiction(
                    registrationJourney.getJurisdiction());
            optional = accounts.isEmpty() ? optional : Optional.of(accounts.get(0));
        }

        // Create mandatory operator account on demand
        OperatorAccount operatorAccount = optional.orElseGet(() -> accountService.createOperatorAccount(
                OperatorAccount.builder()
                        .withJurisdiction(registrationJourney.getJurisdiction())
                        .withBalance(Money.of("0.00", Money.USD))
                        .withName("operator-implicit-" + registrationJourney.getJurisdiction())
                        .withAccountType(AccountType.EXPENSE)
                        .withDescription(RandomData.randomQuote())
                        .withAllowNegative(true)
                        .build()));

        CustomerAccount customerAccount = accountService.createCustomerAccount(
                CustomerAccount.builder()
                        .withJurisdiction(registrationJourney.getJurisdiction())
                        .withForeignId(registrationJourney.getEntityId())
                        .withOperatorId(operatorAccount.getId())
                        .withBalance(Money.of("0.00", Money.USD))
                        .withName(registrationJourney.getName())
                        .withAccountType(AccountType.LIABILITY)
                        .withDescription(RandomData.randomQuote())
                        .withAllowNegative(false)
                        .build());

        grantWelcomeBonus(registrationJourney.getEntityId(), customerAccount, operatorAccount);

        registrationJourney.setOperatorId(operatorAccount.getId());
        registrationJourney.setStatus(Status.APPROVED);
        registrationJourney.setStatusDetail("Welcome bonus granted");
        registrationJourney.setOrigin("wallet-service");

        logger.info("Registration approved and welcome bonus granted: {}", registrationJourney);

        return complete(registrationJourney);
    }

    /**
     * Compensation of the registration (ROLLBACK). Records the step as COMPENSATED (a rollback arriving
     * before its registration is recorded, so the registration is ignored when it comes) and reverses
     * only a bonus this service actually booked: the bonus transaction (id = saga id, the customer id),
     * which never expires, decides, not the saga_step row. The accounts stay. A second rollback changes
     * nothing.
     *
     * @param registrationJourney the current registration state
     */
    @TransactionBoundary
    public void reverseAccounts(RegistrationJourney registrationJourney) {
        UUID sagaId = registrationJourney.getEntityId();

        if (!sagaStepRepository.insertCompensated(sagaId, ACCOUNTS_STEP)) {
            SagaStep step = sagaStepRepository.findForUpdate(sagaId, ACCOUNTS_STEP)
                    .orElseThrow(() -> new IllegalStateException("saga_step vanished: " + sagaId));
            if (step.state() == SagaStep.State.COMPENSATED) {
                logger.debug("Registration rollback already applied: {}", registrationJourney);
                return;
            }
            sagaStepRepository.markCompensated(sagaId, ACCOUNTS_STEP);
        }

        if (!transferService.isBooked(sagaId)) {
            logger.info("Registration rollback with no welcome bonus booked, nothing to reverse: {}",
                    registrationJourney);
            return;
        }

        CustomerAccount customerAccount = accountService.findCustomerAccountByForeignId(sagaId)
                .orElseThrow(() -> new NoSuchAccountException(sagaId));

        // From the account, not the message: a rollback decided by the reaper carries no operator id
        OperatorAccount operatorAccount = accountService.findOperatorAccountById(customerAccount.getOperatorId())
                .orElseThrow(() -> new NoSuchAccountException(customerAccount.getOperatorId()));

        reverseWelcomeBonus(sagaId, customerAccount, operatorAccount);

        logger.info("Registration rejected and welcome bonus reversed: {}", registrationJourney);
    }

    private RegistrationJourney replay(RegistrationJourney registrationJourney, SagaStep step) {
        if (step.state() == SagaStep.State.COMPENSATED) {
            registrationJourney.setStatus(Status.REJECTED);
            registrationJourney.setStatusDetail("Ignored: already compensated");
            logger.info("Registration request ignored, step already compensated: {}", registrationJourney);
            return registrationJourney;
        }
        if (step.outcome() == Status.APPROVED) {
            withOperatorOfAccount(registrationJourney);
        }
        registrationJourney.setStatus(step.outcome());
        registrationJourney.setStatusDetail("Replayed: " + step.outcome());
        logger.debug("Registration request redelivered, replying with the recorded outcome {}: {}",
                step.outcome(), registrationJourney);
        return registrationJourney;
    }

    /**
     * Sets the operator id the original approval carried, from the customer account (no funds read).
     */
    private void withOperatorOfAccount(RegistrationJourney registrationJourney) {
        accountService.findCustomerAccountByForeignId(registrationJourney.getEntityId())
                .ifPresent(account -> registrationJourney.setOperatorId(account.getOperatorId()));
    }

    private RegistrationJourney complete(RegistrationJourney registrationJourney) {
        sagaStepRepository.complete(registrationJourney.getEntityId(), ACCOUNTS_STEP, registrationJourney.getStatus());
        return registrationJourney;
    }

    private void grantWelcomeBonus(UUID idempotencyKey,
                                   CustomerAccount customerAccount,
                                   OperatorAccount operatorAccount) {
        TransferRequest.Builder requestBuilder = TransferRequest.builder()
                .withId(idempotencyKey)
                .withJurisdiction(customerAccount.getJurisdiction())
                .withTransactionType("welcome-bonus")
                .withBookingDate(LocalDate.now(clock))
                .withTransferDate(LocalDate.now(clock))
                .addLeg()
                .withId(customerAccount.getId())
                .withAmount(WELCOME_BONUS)
                .withNote("Welcome bonus from " + operatorAccount.getName())
                .then()
                .addLeg()
                .withId(operatorAccount.getId())
                .withAmount(WELCOME_BONUS.negate())
                .withNote("Welcome bonus grant to " + customerAccount.getName())
                .then();

        transferService.submitTransferRequest(requestBuilder.build());
    }

    private void reverseWelcomeBonus(UUID idempotencyKey,
                                     CustomerAccount customerAccount,
                                     OperatorAccount operatorAccount) {
        TransferRequest.Builder requestBuilder = TransferRequest.builder()
                .withId(TransferIds.reversalOf(idempotencyKey))
                .withJurisdiction(customerAccount.getJurisdiction())
                .withTransactionType("welcome-bonus-reversal")
                .withBookingDate(LocalDate.now(clock))
                .withTransferDate(LocalDate.now(clock))
                .addLeg()
                .withId(customerAccount.getId())
                .withAmount(WELCOME_BONUS.negate())
                .withNote("Welcome bonus redacted by " + operatorAccount.getName())
                .then()
                .addLeg()
                .withId(operatorAccount.getId())
                .withAmount(WELCOME_BONUS)
                .withNote("Welcome bonus reversal for " + customerAccount.getName())
                .then();

        transferService.submitTransferRequest(requestBuilder.build());
    }
}
