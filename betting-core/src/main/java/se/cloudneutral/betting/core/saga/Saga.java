package se.cloudneutral.betting.core.saga;

import java.time.Instant;
import java.util.UUID;

/**
 * A row of the {@code saga} table.
 *
 * @param id       the saga id: the journey's entity id (bet id, customer id)
 * @param type     the journey type, e.g. {@code placement}
 * @param state    the current state
 * @param attempts how often the current step was re-emitted (settlement)
 * @param deadline when the reaper acts on the saga if it is still waiting
 */
public record Saga(UUID id, String type, String state, int attempts, Instant deadline) {
}
