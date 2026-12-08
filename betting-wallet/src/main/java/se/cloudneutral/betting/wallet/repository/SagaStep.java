package se.cloudneutral.betting.wallet.repository;

import java.util.UUID;

import se.cloudneutral.betting.api.model.Status;

/**
 * The recorded state of one saga step in the wallet (table {@code saga_step}).
 *
 * @param outcome the forward step's result, null if the step was compensated before it ran
 */
public record SagaStep(UUID sagaId, String step, State state, Status outcome) {
    public enum State {
        DONE,
        COMPENSATED
    }
}
