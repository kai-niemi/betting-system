package se.cloudneutral.betting.wagering.service;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import se.cloudneutral.betting.api.event.BetPlacementEvent;
import se.cloudneutral.betting.api.event.EventType;
import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.model.BetType;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Outcome;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.saga.SagaRepository;
import se.cloudneutral.betting.core.test.MutableClock;
import se.cloudneutral.betting.wagering.domain.Bet;
import se.cloudneutral.betting.wagering.domain.Race;
import se.cloudneutral.betting.wagering.repository.BetRepository;
import se.cloudneutral.betting.wagering.repository.RaceRepository;
import se.cloudneutral.betting.wagering.web.PlacementRequest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
class BetPlacementServiceTest {
    private static final Jurisdiction JURISDICTION = Jurisdiction.values()[0];

    @Mock
    private BetRepository betRepository;

    @Mock
    private RaceRepository raceRepository;

    @Mock
    private SagaRepository sagaRepository;

    @Mock
    private OutboxRepository outboxRepository;

    private final MutableClock clock = MutableClock.startingAt(Instant.parse("2026-03-15T12:00:00Z"));

    private BetPlacementService service;

    private Race race;

    private Bet bet;

    @BeforeEach
    void setUp() {
        service = new BetPlacementService(betRepository, raceRepository, sagaRepository, outboxRepository,
                clock, Duration.ofMinutes(7));
        race = new Race();
        ReflectionTestUtils.setField(race, "id", UUID.randomUUID());
        race.setOdds(2.0);
        race.setOutcome(Outcome.PENDING);

        bet = new Bet();
        bet.setId(UUID.randomUUID());
        bet.setRace(race);
        bet.setCustomerId(UUID.randomUUID());
        bet.setStake(usd("10.00"));
        bet.setPlacementStatus(Status.PENDING);
        lenient().when(betRepository.findById(bet.getId())).thenReturn(Optional.of(bet));
    }

    @AfterEach
    void clearTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private static Money usd(String amount) {
        return Money.of(amount, Money.USD);
    }

    private BetPlacementEvent reply(Status status, String origin) {
        BetPlacementJourney journey = new BetPlacementJourney();
        journey.setEventId(bet.getId());
        journey.setEntityId(bet.getId());
        journey.setCustomerId(bet.getCustomerId());
        journey.setStake(bet.getStake());
        journey.setStatus(status);
        journey.setOrigin(origin);
        journey.setJurisdiction(JURISDICTION);
        journey.setCustomerName("alice");
        journey.setStatusDetail(status != Status.REJECTED ? "Fine by " + origin
                : origin.equals("wallet-service") ? WALLET_REJECTION : CUSTOMER_REJECTION);
        return new BetPlacementEvent(bet.getId(), EventType.INSERT, journey);
    }

    private static final String WALLET_REJECTION = "Insufficient funds: 3.00 USD";

    private static final String CUSTOMER_REJECTION = "Exhausted spending budget";

    private void givenSagaAwaitingReplies() {
        lenient().when(sagaRepository.transition(eq(bet.getId()), eq("placement"), eq(List.of("AWAITING_REPLIES")),
                any(), any())).thenReturn(true);
    }

    private Optional<BetPlacementJourney> confirm(Status wallet, Status customer) {
        return service.confirmPlacement(reply(wallet, "wallet-service"), reply(customer, "customer-service"));
    }

    private BetPlacementJourney publishedDecision() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(outboxRepository).writeEvent(captor.capture(), eq("placement"));
        return (BetPlacementJourney) captor.getValue();
    }

    // --- placeBet

    private PlacementRequest request(UUID raceId) {
        return new PlacementRequest(bet.getCustomerId(), raceId, usd("10.00"), BetType.WIN);
    }

    @Test
    void placeBetSavesPendingBetAndReturnsJourney() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        when(raceRepository.findRaceForShare(race.getId())).thenReturn(Optional.of(race));
        when(betRepository.save(any(Bet.class))).thenAnswer(invocation -> invocation.getArgument(0));
        UUID betId = UUID.randomUUID();

        BetPlacementJourney journey = service.placeBet(betId, request(race.getId()));

        assertThat(journey.getEventId()).isEqualTo(betId);
        assertThat(journey.getEntityId()).isEqualTo(betId);
        assertThat(journey.getStatus()).isEqualTo(Status.PENDING);
        assertThat(journey.getRaceId()).isEqualTo(race.getId());
        assertThat(journey.getStake()).isEqualTo(usd("10.00"));
        // The saga row is written with the bet, with a 7 minute deadline
        verify(sagaRepository).start(betId, "placement", "AWAITING_REPLIES",
                clock.instant().plus(Duration.ofMinutes(7)), clock.instant());
    }

    @Test
    void raceOpenForBettingUntilItHasAnOutcome() {
        race.setOutcome(null);
        assertThat(race.isOpenForBetting()).isTrue();
        race.setOutcome(Outcome.PENDING);
        assertThat(race.isOpenForBetting()).isTrue();
        race.setOutcome(Outcome.WIN);
        assertThat(race.isOpenForBetting()).isFalse();
        race.setOutcome(Outcome.LOSE);
        assertThat(race.isOpenForBetting()).isFalse();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"0.00", "-1.00"})
    void placeBetWithNonPositiveStakeIsRejected(String stake) {
        TransactionSynchronizationManager.setActualTransactionActive(true);

        Throwable thrown = catchThrowable(() -> service.placeBet(UUID.randomUUID(),
                new PlacementRequest(bet.getCustomerId(), race.getId(), usd(stake), BetType.WIN)));

        assertThat(thrown).isInstanceOf(InvalidPlacementException.class); // 400
        verify(betRepository, never()).save(any());
        verify(raceRepository, never()).findRaceForShare(any());
    }

    @Test
    void placeBetRequiresAnActiveTransaction() {
        assertThat(catchThrowable(() -> service.placeBet(UUID.randomUUID(), request(race.getId()))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Expected existing transaction");
    }

    @ParameterizedTest
    @EnumSource(value = Outcome.class, names = {"WIN", "LOSE"})
    void placeBetOnSettledRaceIsRejected(Outcome outcome) {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        race.setOutcome(outcome);
        lenient().when(raceRepository.findRaceForShare(race.getId())).thenReturn(Optional.of(race));
        lenient().when(betRepository.save(any(Bet.class))).thenAnswer(invocation -> invocation.getArgument(0));

        BetPlacementJourney[] result = new BetPlacementJourney[1];
        Throwable thrown = catchThrowable(() -> result[0] = service.placeBet(UUID.randomUUID(), request(race.getId())));

        // README: "Bet wagering is only allowed on unsettled races"
        verify(betRepository, never()).save(any());
        assertThat(thrown).isInstanceOf(RaceClosedException.class);
    }

    @Test
    void placeBetOnUnknownRaceIsRejectedBeforeSaving() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        UUID unknownRaceId = UUID.randomUUID();
        lenient().when(raceRepository.findRaceForShare(unknownRaceId)).thenReturn(Optional.empty());
        lenient().when(betRepository.save(any(Bet.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Throwable thrown = catchThrowable(() -> service.placeBet(UUID.randomUUID(), request(unknownRaceId)));

        // Rejected cleanly (404) before anything is saved, not discovered later as an FK violation
        assertThat(thrown).isInstanceOf(NoSuchRaceException.class);
        verify(betRepository, never()).save(any());
    }

    // --- confirmPlacement (decided by a listener, published through the outbox)

    @Test
    void bothApprovedApprovesTheBet() {
        givenSagaAwaitingReplies();

        BetPlacementJourney result = confirm(Status.APPROVED, Status.APPROVED).orElseThrow();

        verify(sagaRepository).transition(bet.getId(), "placement", List.of("AWAITING_REPLIES"), "APPROVED",
                clock.instant());
        assertThat(bet.getPlacementStatus()).isEqualTo(Status.APPROVED);
        assertThat(publishedDecision()).isSameAs(result);
        assertThat(result.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(result.getOrigin()).isEqualTo("betting-wagering");
        assertThat(bet.getJurisdiction()).isEqualTo(JURISDICTION);
        assertThat(bet.getCustomerName()).isEqualTo("alice");
        assertThat(result.getStatusDetail()).isEqualTo("Wallet APPROVED, customer APPROVED");
        assertThat(bet.getPlacementStatusDetail()).isEqualTo(result.getStatusDetail());
    }

    @Test
    void bothRejectedRejectsTheBet() {
        givenSagaAwaitingReplies();

        BetPlacementJourney result = confirm(Status.REJECTED, Status.REJECTED).orElseThrow();

        assertThat(bet.getPlacementStatus()).isEqualTo(Status.REJECTED);
        assertThat(result.getStatus()).isEqualTo(Status.REJECTED);
        // As for registration: only a rollback names the rejecting participant's reason
        assertThat(result.getStatusDetail()).isEqualTo("Wallet REJECTED, customer REJECTED");
        assertThat(bet.getPlacementStatusDetail()).isEqualTo(result.getStatusDetail());
    }

    @ParameterizedTest(name = "wallet={0}, customer={1}")
    @MethodSource("splitPairs")
    void oneRejectionRollsBack(Status wallet, Status customer) {
        // Participants compensate from their own records, so the decision needs no origin
        givenSagaAwaitingReplies();

        BetPlacementJourney result = confirm(wallet, customer).orElseThrow();

        assertThat(bet.getPlacementStatus()).isEqualTo(Status.ROLLBACK);
        assertThat(result.getStatus()).isEqualTo(Status.ROLLBACK);
        assertThat(result.getOrigin()).isEqualTo("betting-wagering");
        // The rejecting participant's own reason, on the bet and the published decision
        String reason = wallet == Status.REJECTED ? WALLET_REJECTION : CUSTOMER_REJECTION;
        assertThat(result.getStatusDetail()).isEqualTo(reason);
        assertThat(bet.getPlacementStatusDetail()).isEqualTo(reason);
    }

    static Stream<Arguments> splitPairs() {
        return Stream.of(Arguments.of(Status.APPROVED, Status.REJECTED),
                Arguments.of(Status.REJECTED, Status.APPROVED));
    }

    static Stream<Arguments> undecidablePairs() {
        // Replies are APPROVED or REJECTED; every pair with anything else is left to the reaper
        return EnumSet.allOf(Status.class).stream()
                .flatMap(w -> EnumSet.allOf(Status.class).stream().map(c -> Arguments.of(w, c)))
                .filter(a -> BetPlacementService.decide((Status) a.get()[0], (Status) a.get()[1]).isEmpty());
    }

    @ParameterizedTest(name = "wallet={0}, customer={1}")
    @MethodSource("undecidablePairs")
    void undecidablePairsChangeNothing(Status wallet, Status customer) {
        // No transition, no bet change, no decision; the saga times out
        assertThat(confirm(wallet, customer)).isEmpty();

        assertThat(bet.getPlacementStatus()).isEqualTo(Status.PENDING);
        verifyNoInteractions(sagaRepository, outboxRepository);
    }

    @Test
    void onlyFourPairsAreDecided() {
        assertThat(undecidablePairs().count()).isEqualTo(12);
    }

    @Test
    void duplicateOrLateRepliesChangeNothing() {
        // The saga is no longer AWAITING_REPLIES: decided already, or rolled back by the reaper
        when(sagaRepository.transition(any(), any(), any(), any(), any())).thenReturn(false);

        assertThat(confirm(Status.APPROVED, Status.APPROVED)).isEmpty();

        assertThat(bet.getPlacementStatus()).isEqualTo(Status.PENDING);
        verify(outboxRepository, never()).writeEvent(any(), any());
    }

    @Test
    void decisionHasItsOwnEventIdAndTheBetAsEntity() {
        givenSagaAwaitingReplies();

        BetPlacementJourney decision = confirm(Status.APPROVED, Status.APPROVED).orElseThrow();

        // The request's event id is the bet id; the decision must not overwrite that outbox row
        assertThat(decision.getEventId()).isEqualTo(SagaIds.decisionIdOf(bet.getId())).isNotEqualTo(bet.getId());
        assertThat(decision.getEntityId()).isEqualTo(bet.getId());
        assertThat(decision.getRaceId()).isEqualTo(race.getId());
        assertThat(decision.getCustomerId()).isEqualTo(bet.getCustomerId());
        assertThat(decision.getStake()).isEqualTo(bet.getStake());
    }

    // --- rollbackExpired (reaper)

    @Test
    void expiredPlacementIsRolledBackAndPublished() {
        givenSagaAwaitingReplies();

        assertThat(service.rollbackExpired(bet.getId())).isTrue();

        assertThat(bet.getPlacementStatus()).isEqualTo(Status.ROLLBACK);
        assertThat(bet.getPlacementStatusDetail()).isEqualTo("Timed out waiting for replies");
        BetPlacementJourney decision = publishedDecision();
        assertThat(decision.getStatus()).isEqualTo(Status.ROLLBACK);
        assertThat(decision.getEventId()).isEqualTo(SagaIds.decisionIdOf(bet.getId()));
    }

    @Test
    void expiredPlacementAlreadyDecidedIsLeftAlone() {
        when(sagaRepository.transition(any(), any(), any(), any(), any())).thenReturn(false);

        assertThat(service.rollbackExpired(bet.getId())).isFalse();

        assertThat(bet.getPlacementStatus()).isEqualTo(Status.PENDING);
        verify(outboxRepository, never()).writeEvent(any(), any());
    }
}
