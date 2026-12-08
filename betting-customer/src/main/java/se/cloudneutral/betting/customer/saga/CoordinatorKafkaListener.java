package se.cloudneutral.betting.customer.saga;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.core.annotation.SagaStepAction;
import se.cloudneutral.betting.customer.service.RegistrationService;

/**
 * The coordinator's input for registration: the joined participant replies. The decision is
 * committed and written to the outbox in one transaction; a redelivery is harmless because the saga
 * state change is compare-and-set.
 */
@Component
@SagaStepAction(description = "Decides registrations")
public class CoordinatorKafkaListener {
    private final RegistrationService registrationService;

    public CoordinatorKafkaListener(RegistrationService registrationService) {
        this.registrationService = registrationService;
    }

    @KafkaListener(id = "registration-decision",
            topics = "${app.kafka.topic-prefix:}" + TopicNames.REGISTRATION_REPLIES,
            groupId = "${app.kafka.topic-prefix:}customer-decision",
            properties = {
                    "spring.json.value.default.type=se.cloudneutral.betting.customer.saga.RegistrationReplies",
                    "spring.json.use.type.headers=false"})
    public void onRegistrationReplies(RegistrationReplies replies) {
        registrationService.confirmRegistration(replies.wallet(), replies.wagering());
    }
}
