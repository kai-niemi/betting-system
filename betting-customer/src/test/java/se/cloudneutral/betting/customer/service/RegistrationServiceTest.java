package se.cloudneutral.betting.customer.service;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import se.cloudneutral.betting.api.event.EventType;
import se.cloudneutral.betting.api.event.RegistrationEvent;
import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.saga.SagaRepository;
import se.cloudneutral.betting.core.test.MutableClock;
import se.cloudneutral.betting.customer.domain.Customer;
import se.cloudneutral.betting.customer.repository.CustomerRepository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
class RegistrationServiceTest {
    @Mock
    private CustomerRepository customerRepository;

    @Mock
    private SagaRepository sagaRepository;

    @Mock
    private OutboxRepository outboxRepository;

    private final MutableClock clock = MutableClock.startingAt(Instant.parse("2026-03-15T12:00:00Z"));

    private final RegistrationService service = new RegistrationService();

    private Customer customer;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "customerRepository", customerRepository);
        ReflectionTestUtils.setField(service, "sagaRepository", sagaRepository);
        ReflectionTestUtils.setField(service, "outboxRepository", outboxRepository);
        ReflectionTestUtils.setField(service, "clock", clock);
        ReflectionTestUtils.setField(service, "deadline", Duration.ofMinutes(7));
        customer = Customer.builder().withId(UUID.randomUUID()).withName("alice").withEmail("alice@betting.com")
                .withJurisdiction(Jurisdiction.SE).withStatus(Status.PENDING)
                .withSpendingBudget(Money.of("1000.00", "USD")).build();
        lenient().when(customerRepository.findById(customer.getId())).thenReturn(Optional.of(customer));
    }

    private RegistrationEvent reply(Status status, String origin, String detail) {
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEventId(customer.getId());
        journey.setEntityId(customer.getId());
        journey.setStatus(status);
        journey.setOrigin(origin);
        journey.setStatusDetail(detail);
        journey.setOperatorId(origin.equals("wallet-service") ? UUID.randomUUID() : null);
        return new RegistrationEvent(customer.getId(), EventType.INSERT, journey);
    }

    private void givenSagaAwaitingReplies() {
        lenient().when(sagaRepository.transition(eq(customer.getId()), eq("registration"),
                eq(List.of("AWAITING_REPLIES")), any(), any())).thenReturn(true);
    }

    private RegistrationJourney publishedDecision() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(outboxRepository).writeEvent(captor.capture(), eq("registration"));
        return (RegistrationJourney) captor.getValue();
    }

    @Test
    void bothApprovedApprovesTheCustomer() {
        givenSagaAwaitingReplies();
        RegistrationEvent wallet = reply(Status.APPROVED, "wallet-service", "Welcome bonus granted");

        service.confirmRegistration(wallet, reply(Status.APPROVED, "betting-wagering", "Jurisdiction licensed"));

        assertThat(customer.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(customer.getOperatorId()).isEqualTo(wallet.getPayload().getOperatorId());
        assertThat(customer.getStatusDetail()).isEqualTo("Wallet APPROVED, wagering APPROVED");
        RegistrationJourney decision = publishedDecision();
        assertThat(decision.getStatus()).isEqualTo(Status.APPROVED);
        // Not the request's id (the customer id), or the outbox UPSERT would overwrite the request row
        assertThat(decision.getEventId()).isEqualTo(SagaIds.decisionIdOf(customer.getId()));
        assertThat(decision.getEntityId()).isEqualTo(customer.getId());
    }

    @Test
    void blockedJurisdictionRollsBackWithWageringsReason() {
        givenSagaAwaitingReplies();

        service.confirmRegistration(reply(Status.APPROVED, "wallet-service", "Welcome bonus granted"),
                reply(Status.REJECTED, "betting-wagering", "Jurisdiction not licensed: SE"));

        assertThat(customer.getStatus()).isEqualTo(Status.ROLLBACK);
        RegistrationJourney decision = publishedDecision();
        assertThat(decision.getStatus()).isEqualTo(Status.ROLLBACK);
        assertThat(decision.getStatusDetail()).isEqualTo("Jurisdiction not licensed: SE");
        assertThat(customer.getStatusDetail()).isEqualTo("Jurisdiction not licensed: SE");
    }

    @Test
    void duplicateOrLateRepliesChangeNothing() {
        when(sagaRepository.transition(any(), any(), any(), any(), any())).thenReturn(false);

        assertThat(service.confirmRegistration(reply(Status.APPROVED, "wallet-service", ""),
                reply(Status.APPROVED, "betting-wagering", ""))).isEmpty();

        assertThat(customer.getStatus()).isEqualTo(Status.PENDING);
        verify(outboxRepository, never()).writeEvent(any(), any());
    }

    @Test
    void undecidablePairsChangeNothing() {
        for (Status wallet : EnumSet.allOf(Status.class)) {
            for (Status wagering : EnumSet.allOf(Status.class)) {
                if (RegistrationService.decide(wallet, wagering).isEmpty()) {
                    assertThat(service.confirmRegistration(reply(wallet, "wallet-service", ""),
                            reply(wagering, "betting-wagering", ""))).isEmpty();
                }
            }
        }
        verifyNoInteractions(sagaRepository, outboxRepository);
    }

    @Test
    void expiredRegistrationIsRolledBackAndPublished() {
        givenSagaAwaitingReplies();

        assertThat(service.rollbackExpired(customer.getId())).isTrue();

        assertThat(customer.getStatus()).isEqualTo(Status.ROLLBACK);
        assertThat(customer.getStatusDetail()).isEqualTo("Timed out waiting for replies");
        assertThat(publishedDecision().getStatus()).isEqualTo(Status.ROLLBACK);
    }
}
