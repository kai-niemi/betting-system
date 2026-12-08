package se.cloudneutral.betting.customer.saga;

import java.time.Clock;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.core.saga.Saga;
import se.cloudneutral.betting.core.saga.SagaRepository;
import se.cloudneutral.betting.customer.service.RegistrationService;

/**
 * Rolls back registrations whose replies didn't arrive (or were never paired) by the deadline.
 * Each saga is handled in its own transaction with a compare-and-set, so concurrent runs are safe.
 */
@Component
public class SagaReaper {
    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final SagaRepository sagaRepository;

    private final RegistrationService registrationService;

    private final Clock clock;

    private final int batchSize;

    public SagaReaper(SagaRepository sagaRepository,
                      RegistrationService registrationService,
                      Clock clock,
                      @Value("${app.saga.reaper-batch:100}") int batchSize) {
        this.sagaRepository = sagaRepository;
        this.registrationService = registrationService;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${app.saga.reaper-interval:PT30S}",
            initialDelayString = "${app.saga.reaper-interval:PT30S}")
    public void scheduledRun() {
        reap();
    }

    /**
     * One reaper pass.
     *
     * @return the number of due sagas found
     */
    public int reap() {
        // The repository opens its own transaction for the read
        List<Saga> due = sagaRepository.findDue(List.of(RegistrationService.AWAITING_REPLIES), clock.instant(),
                batchSize);
        for (Saga saga : due) {
            try {
                registrationService.rollbackExpired(saga.id());
            } catch (RuntimeException e) {
                logger.warn("Reaper failed on saga {}, will try again next run", saga, e);
            }
        }
        return due.size();
    }
}
