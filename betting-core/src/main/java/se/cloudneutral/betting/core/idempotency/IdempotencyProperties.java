package se.cloudneutral.betting.core.idempotency;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param retention how long an idempotency record stays live after it is claimed. Expired records
 *                  are deleted by the database (row-level TTL on {@code expires_at}).
 */
@ConfigurationProperties(prefix = "app.idempotency")
public record IdempotencyProperties(
        Duration retention
) {
}
