package se.cloudneutral.betting.core.saga;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Saga state of the journeys a service coordinates. Every state change is a compare-and-set,
 * so a duplicate or late input changes nothing and the caller can skip its side effects. Times are
 * passed in from the service clock, never taken from the database, so tests can move them.
 */
public interface SagaRepository {
    /**
     * Records a new saga in the current transaction.
     */
    void start(UUID id, String type, String state, Instant deadline, Instant now);

    /**
     * Moves the saga from one of {@code from} to {@code to}.
     *
     * @return false if the saga is missing or in another state (duplicate or late input)
     */
    boolean transition(UUID id, String type, Collection<String> from, String to, Instant now);

    /**
     * Counts one more attempt and sets a new deadline, if the saga is still in {@code state}
     * with {@code attempts} attempts.
     *
     * @return false if another reaper run got there first
     */
    boolean retry(UUID id, String type, String state, int attempts, Instant deadline, Instant now);

    Optional<Saga> find(UUID id, String type);

    /**
     * Sagas in one of {@code states} whose deadline has passed, oldest deadline first.
     */
    List<Saga> findDue(Collection<String> states, Instant now, int limit);
}
