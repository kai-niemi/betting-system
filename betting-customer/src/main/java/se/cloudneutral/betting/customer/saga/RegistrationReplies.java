package se.cloudneutral.betting.customer.saga;

import se.cloudneutral.betting.api.event.RegistrationEvent;

/**
 * Both participants' replies to one registration, as paired by the stream join. The join only
 * correlates; the decision is taken by {@link CoordinatorKafkaListener} in one transaction.
 */
public record RegistrationReplies(RegistrationEvent wallet, RegistrationEvent wagering) {
}
