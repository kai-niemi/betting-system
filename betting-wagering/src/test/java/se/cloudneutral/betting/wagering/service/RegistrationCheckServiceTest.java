package se.cloudneutral.betting.wagering.service;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@Tag("unit")
class RegistrationCheckServiceTest {
    private final OutboxRepository outboxRepository = mock(OutboxRepository.class);

    private static RegistrationJourney registration(Jurisdiction jurisdiction) {
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEntityId(UUID.randomUUID());
        journey.setEventId(journey.getEntityId());
        journey.setJurisdiction(jurisdiction);
        journey.setStatus(Status.PENDING);
        return journey;
    }

    @Test
    void everyJurisdictionIsLicensedByDefault() {
        RegistrationCheckService service = new RegistrationCheckService(outboxRepository, List.of());

        RegistrationJourney reply = service.checkRegistration(registration(Jurisdiction.SE));

        assertThat(reply.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(reply.getOrigin()).isEqualTo("betting-wagering");
        verify(outboxRepository).writeEvent(reply, "registration");
    }

    @Test
    void blockedJurisdictionIsRejected() {
        RegistrationCheckService service = new RegistrationCheckService(outboxRepository, List.of(" se ", "", "DE"));

        RegistrationJourney reply = service.checkRegistration(registration(Jurisdiction.SE));

        assertThat(reply.getStatus()).isEqualTo(Status.REJECTED);
        assertThat(reply.getStatusDetail()).isEqualTo("Jurisdiction not licensed: SE");
        verify(outboxRepository).writeEvent(reply, "registration");
    }

    @Test
    void otherJurisdictionsStayLicensed() {
        RegistrationCheckService service = new RegistrationCheckService(outboxRepository, List.of("SE"));

        assertThat(service.checkRegistration(registration(Jurisdiction.FI)).getStatus()).isEqualTo(Status.APPROVED);
    }
}
