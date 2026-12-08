package se.cloudneutral.betting.customer.repository;

import java.time.OffsetDateTime;
import java.util.UUID;

import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;

/**
 * The recorded state of one saga step in this service (table {@code saga_step}).
 *
 * @param outcome     the forward step's result, null if the step was compensated before it ran
 * @param amount      credits taken, null unless the outcome is APPROVED
 * @param periodStart spending period the credits were taken in, null if none were taken
 */
public record SagaStep(UUID sagaId, String step, State state, Status outcome, Money amount,
                       OffsetDateTime periodStart) {
    public enum State {
        DONE,
        COMPENSATED
    }
}
