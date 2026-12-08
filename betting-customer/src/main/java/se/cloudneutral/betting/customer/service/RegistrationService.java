package se.cloudneutral.betting.customer.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.Assert;

import se.cloudneutral.betting.api.event.RegistrationEvent;
import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.OutboxOperation;
import se.cloudneutral.betting.core.annotation.SagaCoordinator;
import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.core.annotation.TransactionMandatory;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.saga.SagaRepository;
import se.cloudneutral.betting.customer.domain.Customer;
import se.cloudneutral.betting.customer.repository.CustomerRepository;
import se.cloudneutral.betting.customer.web.model.RegistrationRequest;

@Service
@SagaCoordinator("registration")
public class RegistrationService {
    public static final String SAGA_TYPE = "registration";

    public static final String AWAITING_REPLIES = "AWAITING_REPLIES";

    public static RegistrationJourney toRegistration(Customer entity) {
        RegistrationJourney registrationJourney = new RegistrationJourney();
        registrationJourney.setEventId(entity.getId());
        registrationJourney.setEntityId(entity.getId());
        registrationJourney.setOperatorId(entity.getOperatorId());
        registrationJourney.setStatus(entity.getStatus());
        registrationJourney.setEmail(entity.getEmail());
        registrationJourney.setName(entity.getName());
        registrationJourney.setJurisdiction(entity.getJurisdiction());
        return registrationJourney;
    }

    /**
     * The decision for a pair of participant replies, or empty for a pair this coordinator can't
     * decide (replies are APPROVED or REJECTED; anything else is left to the reaper).
     */
    static Optional<Status> decide(Status wallet, Status wagering) {
        if (wallet == Status.APPROVED && wagering == Status.APPROVED) {
            return Optional.of(Status.APPROVED);
        }
        if (wallet == Status.REJECTED && wagering == Status.REJECTED) {
            return Optional.of(Status.REJECTED);
        }
        if ((wallet == Status.APPROVED && wagering == Status.REJECTED)
            || (wallet == Status.REJECTED && wagering == Status.APPROVED)) {
            return Optional.of(Status.ROLLBACK);
        }
        return Optional.empty();
    }

    private final Logger logger = LoggerFactory.getLogger(getClass());

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private SagaRepository sagaRepository;

    @Autowired
    private OutboxRepository outboxRepository;

    @Autowired
    private Clock clock;

    @Value("${app.saga.registration-deadline:PT7M}")
    private Duration deadline;

    /**
     * Starts the registration journey: the customer, its saga row and the request (through the
     * outbox) in one transaction.
     */
    @TransactionMandatory
    @OutboxOperation(aggregateType = "registration")
    public RegistrationJourney registerCustomer(UUID customerId, RegistrationRequest registrationRequest) {
        Assert.isTrue(TransactionSynchronizationManager.isActualTransactionActive(),
                "Expected existing transaction - check advisor @Order");

        Customer customer = Customer.builder()
                .withId(customerId)
                .withStatus(Status.PENDING)
                .withName(registrationRequest.name())
                .withEmail(registrationRequest.email())
                .withJurisdiction(registrationRequest.jurisdiction())
                .withOperatorId(registrationRequest.operatorId())
                .withSpendingBudget(Money.of("100.00", "USD"))
                .build();

        RegistrationJourney journey = toRegistration(customerRepository.save(customer));

        Instant now = clock.instant();
        sagaRepository.start(customerId, SAGA_TYPE, AWAITING_REPLIES, now.plus(deadline), now);

        return journey;
    }

    /**
     * Decides a registration from both participants' replies: moves the saga out of
     * AWAITING_REPLIES, updates the customer and writes the decision to the outbox, in one
     * transaction. A duplicate or late pair changes nothing.
     *
     * @return the published decision, or empty if nothing was decided
     */
    @TransactionBoundary
    public Optional<RegistrationJourney> confirmRegistration(RegistrationEvent fromWallet,
                                                             RegistrationEvent fromWagering) {
        RegistrationJourney walletPayload = fromWallet.getPayload();
        RegistrationJourney wageringPayload = fromWagering.getPayload();
        UUID customerId = walletPayload.getEntityId();

        Optional<Status> decision = decide(walletPayload.getStatus(), wageringPayload.getStatus());
        if (decision.isEmpty()) {
            logger.warn("Registration replies can't be decided (wallet {}, wagering {}), left to the reaper: {}",
                    walletPayload.getStatus(), wageringPayload.getStatus(), customerId);
            return Optional.empty();
        }

        if (!sagaRepository.transition(customerId, SAGA_TYPE, List.of(AWAITING_REPLIES), decision.get().name(),
                clock.instant())) {
            logger.info("Registration replies ignored, saga already decided or unknown: {}", customerId);
            return Optional.empty();
        }

        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> new IllegalStateException("Saga without customer: " + customerId));
        customer.setStatus(decision.get());
        if (walletPayload.getOperatorId() != null) {
            customer.setOperatorId(walletPayload.getOperatorId());
        }

        String detail = decision.get() == Status.ROLLBACK
                ? (walletPayload.getStatus() == Status.REJECTED ? walletPayload : wageringPayload).getStatusDetail()
                : "Wallet " + walletPayload.getStatus() + ", wagering " + wageringPayload.getStatus();
        RegistrationJourney journey = publishDecision(customer, detail);
        logger.info("Registration decided: {}", journey);
        return Optional.of(journey);
    }

    /**
     * Reaper: rolls back a registration whose replies didn't arrive by the deadline. The wallet
     * reverses the welcome bonus if it booked one.
     *
     * @return false if the saga was decided in the meantime
     */
    @TransactionBoundary
    public boolean rollbackExpired(UUID customerId) {
        if (!sagaRepository.transition(customerId, SAGA_TYPE, List.of(AWAITING_REPLIES), Status.ROLLBACK.name(),
                clock.instant())) {
            return false;
        }
        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> new IllegalStateException("Saga without customer: " + customerId));
        customer.setStatus(Status.ROLLBACK);

        RegistrationJourney journey = publishDecision(customer, "Timed out waiting for replies");
        logger.warn("Registration timed out and rolled back: {}", journey);
        return true;
    }

    private RegistrationJourney publishDecision(Customer customer, String detail) {
        customer.setStatusDetail(detail);
        RegistrationJourney journey = toRegistration(customer);
        journey.setEventId(SagaIds.decisionIdOf(customer.getId()));
        journey.setStatusDetail(detail);
        journey.setOrigin("customer-service");
        outboxRepository.writeEvent(journey, "registration");
        return journey;
    }
}
