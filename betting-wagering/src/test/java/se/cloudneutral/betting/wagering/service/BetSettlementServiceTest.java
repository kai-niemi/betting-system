package se.cloudneutral.betting.wagering.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import se.cloudneutral.betting.api.event.SagaIds;
import se.cloudneutral.betting.api.http.BetSettlementJourney;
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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
class BetSettlementServiceTest {
    @Mock
    private BetRepository betRepository;

    @Mock
    private RaceRepository raceRepository;

    @Mock
    private OutboxRepository outboxRepository;

    @Mock
    private SagaRepository sagaRepository;

    private final MutableClock clock = MutableClock.startingAt(Instant.parse("2026-03-15T12:00:00Z"));

    private BetSettlementService service;

    private Race race;

    private Bet bet;

    @BeforeEach
    void setUp() {
        service = new BetSettlementService(betRepository, raceRepository, outboxRepository, sagaRepository,
                clock, Duration.ofMinutes(2));
        race = new Race();
        ReflectionTestUtils.setField(race, "id", UUID.randomUUID());
        race.setOutcome(Outcome.PENDING);
        lenient().when(raceRepository.findRaceForUpdate(race.getId())).thenReturn(Optional.of(race));
        bet = bet("10.00");
        lenient().when(betRepository.findById(bet.getId())).thenReturn(Optional.of(bet));
    }

    private Bet bet(String stake) {
        Bet b = new Bet();
        b.setId(UUID.randomUUID());
        b.setRace(race);
        b.setCustomerId(UUID.randomUUID());
        b.setStake(usd(stake));
        b.setPlacementStatus(Status.APPROVED);
        return b;
    }

    private static Money usd(String amount) {
        return Money.of(amount, Money.USD);
    }

    private List<BetSettlementJourney> writtenSettlements(int expected) {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(outboxRepository, times(expected)).writeEvent(captor.capture(), eq("settlement"));
        return captor.getAllValues().stream().map(BetSettlementJourney.class::cast).toList();
    }

    // --- settleBets

    @ParameterizedTest(name = "stake {0} at odds {1} pays {2}")
    @CsvSource({
            "10.00, 2.0, 30.00",
            "10.00, 2.1, 31.00",
            "10.00, 0.5, 15.00",
            "0.15,  2.1, 0.47",  // 0.315 -> 0.32 (HALF_EVEN), + 0.15
    })
    void winPaysStakeTimesOddsPlusStake(String stake, double odds, String payout) {
        // Fractional odds: a win pays stake * odds + stake. The README's "bet amount
        // plus the odds" read literally is stake + odds. Pins the code's formula.
        race.setOdds(odds);
        Bet b = bet(stake);
        when(betRepository.findUnsettledBetsWithRaceId(race.getId())).thenReturn(List.of(b));

        service.settleBets(race.getId(), Outcome.WIN);

        assertThat(b.getPayout()).isEqualTo(usd(payout));
        BetSettlementJourney settlement = writtenSettlements(1).get(0);
        assertThat(settlement.getPayout()).isEqualTo(usd(payout));
        assertThat(settlement.getStatus()).isEqualTo(Status.PENDING);
        assertThat(settlement.getEntityId()).isEqualTo(b.getId());
        assertThat(settlement.getOrigin()).isEqualTo("betting-wagering");
        assertThat(settlement.getEventId()).isNotNull();
    }

    @Test
    void winStartsASettlementSagaWithAStableEventId() {
        race.setOdds(2.0);
        when(betRepository.findUnsettledBetsWithRaceId(race.getId())).thenReturn(List.of(bet));

        service.settleBets(race.getId(), Outcome.WIN);

        // One id per bet, so a re-sent request pays once (it is the wallet's transaction id)
        assertThat(writtenSettlements(1).get(0).getEventId()).isEqualTo(SagaIds.settlementIdOf(bet.getId()));
        verify(sagaRepository).start(bet.getId(), "settlement", "AWAITING_PAYOUT",
                clock.instant().plus(Duration.ofMinutes(2)), clock.instant());
        assertThat(bet.getSettlementStatus()).isEqualTo(Status.PENDING);
        assertThat(bet.getSettlementStatusDetail()).isEqualTo("Payout requested");
        assertThat(bet.isSettled()).isFalse();
    }

    @Test
    void loseIsSettledDirectlyWithoutSagaOrEvent() {
        race.setOdds(2.0);
        when(betRepository.findUnsettledBetsWithRaceId(race.getId())).thenReturn(List.of(bet));

        service.settleBets(race.getId(), Outcome.LOSE);

        assertThat(bet.getPayout()).isEqualTo(usd("-10.00"));
        assertThat(bet.getSettlementStatus()).isEqualTo(Status.APPROVED);
        assertThat(bet.getSettlementStatusDetail()).isEqualTo("Lost, nothing to pay");
        assertThat(bet.isSettled()).isTrue();
        verifyNoInteractions(sagaRepository, outboxRepository);
    }

    @Test
    void raceOutcomeIsUpdated() {
        when(betRepository.findUnsettledBetsWithRaceId(race.getId())).thenReturn(List.of());

        service.settleBets(race.getId(), Outcome.WIN);

        verify(raceRepository).updateRaceOutcome(race.getId(), Outcome.WIN);
    }

    @ParameterizedTest
    @EnumSource(value = Outcome.class, names = {"WIN", "LOSE"})
    void settlingASettledRaceIsRejected(Outcome earlier) {
        // A second settlement must not write new payout requests
        race.setOutcome(earlier);

        assertThat(catchThrowable(() -> service.settleBets(race.getId(), Outcome.WIN)))
                .isInstanceOf(RaceClosedException.class);

        verifyNoInteractions(betRepository, sagaRepository, outboxRepository);
        verify(raceRepository, never()).updateRaceOutcome(any(), any());
    }

    @Test
    void settlingAnUnknownRaceIsNotFound() {
        UUID unknown = UUID.randomUUID();
        when(raceRepository.findRaceForUpdate(unknown)).thenReturn(Optional.empty());

        assertThat(catchThrowable(() -> service.settleBets(unknown, Outcome.WIN)))
                .isInstanceOf(NoSuchRaceException.class);
    }

    @Test
    void settlementIsRefusedWhilePlacementsAreInFlight() {
        when(betRepository.existsPlacementInFlight(race.getId())).thenReturn(true);

        assertThat(catchThrowable(() -> service.settleBets(race.getId(), Outcome.WIN)))
                .isInstanceOf(PlacementsInFlightException.class)
                .hasMessageContaining("placements in flight");

        verify(betRepository, never()).findUnsettledBetsWithRaceId(any());
        verify(raceRepository, never()).updateRaceOutcome(any(), any());
        verifyNoInteractions(sagaRepository, outboxRepository);
    }

    @Test
    void pendingIsNotASettlementOutcome() {
        assertThat(catchThrowable(() -> service.settleBets(race.getId(), Outcome.PENDING)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- confirmPayout

    private BetSettlementJourney payoutReply(Status status) {
        BetSettlementJourney reply = new BetSettlementJourney();
        reply.setEventId(SagaIds.settlementIdOf(bet.getId()));
        reply.setEntityId(bet.getId());
        reply.setStatus(status);
        reply.setOrigin("wallet-service");
        reply.setStatusDetail(status == Status.APPROVED ? "Bet payout approved"
                : status == Status.REJECTED ? "No such customer account" : null);
        return reply;
    }

    @Test
    void approvedPayoutSettlesTheBet() {
        when(sagaRepository.transition(bet.getId(), "settlement", List.of("AWAITING_PAYOUT", "ABANDONED"), "PAID",
                clock.instant())).thenReturn(true);

        assertThat(service.confirmPayout(payoutReply(Status.APPROVED))).isTrue();

        assertThat(bet.isSettled()).isTrue();
        assertThat(bet.getSettlementStatus()).isEqualTo(Status.APPROVED);
        assertThat(bet.getSettlementStatusDetail()).isEqualTo("Bet payout approved");
    }

    @Test
    void duplicatePayoutReplyChangesNothing() {
        when(sagaRepository.transition(any(), any(), any(), any(), any())).thenReturn(false);

        assertThat(service.confirmPayout(payoutReply(Status.APPROVED))).isFalse();

        assertThat(bet.isSettled()).isFalse();
    }

    @Test
    void payoutRejectedByTheWalletIsAbandoned() {
        when(sagaRepository.transition(bet.getId(), "settlement", List.of("AWAITING_PAYOUT"), "ABANDONED",
                clock.instant())).thenReturn(true);

        assertThat(service.confirmPayout(payoutReply(Status.REJECTED))).isFalse();

        verify(sagaRepository).transition(bet.getId(), "settlement", List.of("AWAITING_PAYOUT"), "ABANDONED",
                clock.instant());
        assertThat(bet.isSettled()).isFalse();
        // The wallet's reason is all that tells a reader why the bet stays unsettled
        assertThat(bet.getSettlementStatusDetail()).isEqualTo("No such customer account");
        verifyNoInteractions(outboxRepository);
    }

    @Test
    void payoutReplyNeitherApprovedNorRejectedIsLeftToTheReaper() {
        assertThat(service.confirmPayout(payoutReply(Status.PENDING))).isFalse();

        verifyNoInteractions(sagaRepository);
        assertThat(bet.isSettled()).isFalse();
    }

    // --- retryPayout (reaper)

    @Test
    void retryResendsTheSameEventAndCountsTheAttempt() {
        bet.setPayout(usd("30.00"));
        when(sagaRepository.retry(bet.getId(), "settlement", "AWAITING_PAYOUT", 0,
                clock.instant().plus(Duration.ofMinutes(2)), clock.instant())).thenReturn(true);

        service.retryPayout(bet.getId(), 0);

        BetSettlementJourney resent = writtenSettlements(1).get(0);
        assertThat(resent.getEventId()).isEqualTo(SagaIds.settlementIdOf(bet.getId()));
        assertThat(resent.getPayout()).isEqualTo(usd("30.00"));
        assertThat(resent.getStatus()).isEqualTo(Status.PENDING);
    }

    @Test
    void retryLosingTheRaceToAnotherReaperDoesNothing() {
        when(sagaRepository.retry(any(), any(), any(), anyInt(), any(), any())).thenReturn(false);

        service.retryPayout(bet.getId(), 2);

        verifyNoInteractions(outboxRepository);
    }

    @Test
    void retryIsNeverCappedWhileThePayoutIsUnconfirmed() {
        when(sagaRepository.retry(bet.getId(), "settlement", "AWAITING_PAYOUT", 50,
                clock.instant().plus(Duration.ofMinutes(2)), clock.instant())).thenReturn(true);

        service.retryPayout(bet.getId(), 50);

        verify(sagaRepository, never()).transition(any(), any(), any(), any(), any());
        assertThat(writtenSettlements(1).get(0).getStatusDetail()).isEqualTo("Payout re-sent, attempt 52");
        assertThat(bet.getSettlementStatusDetail()).isEqualTo("Payout re-sent, attempt 52");
    }
}
