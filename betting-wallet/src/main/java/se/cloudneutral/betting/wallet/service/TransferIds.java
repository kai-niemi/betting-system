package se.cloudneutral.betting.wallet.service;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Deterministic transfer ids. A compensating transfer must not reuse the id of the transfer it
 * reverses (the idempotency check would skip it), and must get the same id on every redelivery
 * (or it would be booked more than once).
 */
public final class TransferIds {
    private TransferIds() {
    }

    /**
     * @param originalId id of the transfer being reversed
     * @return a name-based (v3) UUID derived from {@code originalId + ":reversal"}
     */
    public static UUID reversalOf(UUID originalId) {
        return UUID.nameUUIDFromBytes((originalId + ":reversal").getBytes(StandardCharsets.UTF_8));
    }
}
