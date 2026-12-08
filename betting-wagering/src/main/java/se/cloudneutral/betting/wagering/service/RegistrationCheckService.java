package se.cloudneutral.betting.wagering.service;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.core.outbox.OutboxRepository;

/**
 * Wagering's step in the registration journey: the operator may only take bets in licensed markets,
 * so a registration from a jurisdiction listed in {@code app.registration.blocked-jurisdictions}
 * (empty by default) is rejected, and the customer service rolls the registration back. The answer
 * is a pure function of the jurisdiction and the configuration, so a redelivery gives the same reply.
 */
@Service
public class RegistrationCheckService {
    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final OutboxRepository outboxRepository;

    private final Set<Jurisdiction> blocked;

    public RegistrationCheckService(OutboxRepository outboxRepository,
                                    @Value("${app.registration.blocked-jurisdictions:}") List<String> blocked) {
        this.outboxRepository = outboxRepository;
        this.blocked = EnumSet.noneOf(Jurisdiction.class);
        blocked.stream()
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> Jurisdiction.valueOf(s.toUpperCase(Locale.ROOT)))
                .forEach(this.blocked::add);
    }

    @TransactionBoundary
    public RegistrationJourney checkRegistration(RegistrationJourney registration) {
        registration.setOrigin("betting-wagering");
        if (blocked.contains(registration.getJurisdiction())) {
            registration.setStatus(Status.REJECTED);
            registration.setStatusDetail("Jurisdiction not licensed: " + registration.getJurisdiction());
            logger.warn("Registration rejected: {}", registration);
        } else {
            registration.setStatus(Status.APPROVED);
            registration.setStatusDetail("Jurisdiction licensed");
            logger.info("Registration approved: {}", registration);
        }
        outboxRepository.writeEvent(registration, "registration");
        return registration;
    }
}
