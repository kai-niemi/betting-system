package se.cloudneutral.betting.core.idempotency;

public record IdempotencyResult<T>(
        T resource,
        boolean replayed
) {
}