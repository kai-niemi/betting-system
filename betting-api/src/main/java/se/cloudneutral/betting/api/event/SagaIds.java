package se.cloudneutral.betting.api.event;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Event ids derived from the saga id (the journey's entity id), so a retried step re-emits the
 * same message. The saga id itself identifies the journey; event ids identify messages.
 */
public abstract class SagaIds {
    private SagaIds() {
    }

    /**
     * The coordinator's decision for a placement or registration. Distinct from the request's
     * event id, which is the saga id: the outbox key is the event id, and the decision must not
     * overwrite the request row.
     */
    public static UUID decisionIdOf(UUID sagaId) {
        return derive(sagaId, ":decision");
    }

    /**
     * The settlement request for a bet, also the wallet's payout transaction id: one payout per bet.
     */
    public static UUID settlementIdOf(UUID betId) {
        return derive(betId, ":settlement");
    }

    private static UUID derive(UUID id, String suffix) {
        return UUID.nameUUIDFromBytes((id + suffix).getBytes(StandardCharsets.UTF_8));
    }
}
