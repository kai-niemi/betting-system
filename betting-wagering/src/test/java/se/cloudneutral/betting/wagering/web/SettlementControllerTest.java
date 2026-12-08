package se.cloudneutral.betting.wagering.web;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import se.cloudneutral.betting.api.model.Outcome;
import se.cloudneutral.betting.wagering.domain.Race;
import se.cloudneutral.betting.wagering.service.BetSettlementService;
import se.cloudneutral.betting.wagering.service.PlacementsInFlightException;
import se.cloudneutral.betting.wagering.service.RaceService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
class SettlementControllerTest {
    @Mock
    private RaceService raceService;

    @Mock
    private BetSettlementService betSettlementService;

    @InjectMocks
    private SettlementController controller;

    private static Race race() {
        Race race = new Race();
        ReflectionTestUtils.setField(race, "id", UUID.randomUUID());
        return race;
    }

    @Test
    void bulkSettlementSkipsARaceWithPlacementsInFlightWithAWarning() {
        Race inFlight = race();
        Race ready = race();
        when(raceService.findRacesWithUnsettledBets(any()))
                .thenReturn(new PageImpl<>(List.of(inFlight, ready), PageRequest.ofSize(32), 2));
        doThrow(new PlacementsInFlightException("Race has placements in flight: " + inFlight.getId()))
                .when(betSettlementService).settleBets(inFlight.getId(), Outcome.WIN);

        ListAppender<ILoggingEvent> log = new ListAppender<>();
        Logger controllerLogger = (Logger) LoggerFactory.getLogger(SettlementController.class);
        log.start();
        controllerLogger.addAppender(log);
        try {
            assertThat(controller.settleBets(new SettlementRequest(Outcome.WIN))).isNotNull();
        } finally {
            controllerLogger.detachAppender(log);
        }

        verify(betSettlementService).settleBets(ready.getId(), Outcome.WIN);
        assertThat(log.list).anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains("placements in flight")
                    .contains(inFlight.getId().toString());
        });
    }
}
