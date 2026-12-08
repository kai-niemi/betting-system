package se.cloudneutral.betting.wagering.saga;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.api.event.RegistrationEvent;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.SagaStepAction;
import se.cloudneutral.betting.wagering.service.RegistrationCheckService;

/**
 * Event listener for the customer registration journey (Saga).
 * <p>
 * Wagering's step is to check that the customer's jurisdiction is a licensed market
 * ({@link RegistrationCheckService}). It has nothing to compensate.
 */
@Component
@SagaStepAction(description = "Receives registration events and checks the jurisdiction")
public class WageringKafkaListener {
    private final Logger logger = LoggerFactory.getLogger(getClass());

    @Autowired
    private RegistrationCheckService registrationCheckService;

    @KafkaListener(id = "registration", topics = "${app.kafka.topic-prefix:}"
                                                 + TopicNames.REGISTRATION, groupId = "${app.kafka.topic-prefix:}betting",
            properties = {"spring.json.value.default.type=se.cloudneutral.betting.api.event.RegistrationEvent"})
    public void onRegistrationEvent(RegistrationEvent event) {
        RegistrationJourney registrationJourney = event.getPayload();
        if (registrationJourney.getStatus().equals(Status.PENDING)) {
            registrationCheckService.checkRegistration(registrationJourney);
        } else {
            logger.debug("Registration event received with status: %s".formatted(registrationJourney.getStatus()));
        }
    }
}
