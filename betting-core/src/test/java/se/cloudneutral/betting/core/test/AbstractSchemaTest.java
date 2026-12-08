package se.cloudneutral.betting.core.test;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import se.cloudneutral.betting.core.idempotency.IdempotencyRepository;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Schema checks against the migrated {@code *_it} database. Clean migration to an empty
 * database and idempotence on restart are covered by the {@code *ProductionMigrationStrategyTest}s.
 * Subclasses are annotated {@link IntegrationTest}.
 */
public abstract class AbstractSchemaTest {
    @Autowired
    private DataSource dataSource;

    @Autowired
    private IdempotencyRepository idempotencyRepository;

    /**
     * @return table name to the TTL interval as CockroachDB prints it, e.g. {@code 01:00:00}
     */
    protected abstract Map<String, String> expectedTtls();

    private JdbcTemplate jdbc() {
        return new JdbcTemplate(dataSource);
    }

    @Test
    void outboxComputedColumnsComeFromThePayload() {
        UUID eventId = UUID.randomUUID();
        UUID entityId = UUID.randomUUID();
        // An aggregate type no changefeed selects, so nothing is published
        String json = "{\"eventId\":\"%s\",\"entityId\":\"%s\",\"probe\":true}".formatted(eventId, entityId);
        JdbcTemplate jdbc = jdbc();

        jdbc.update("INSERT INTO outbox (aggregate_type, payload) VALUES ('schema-test', ?::JSONB)", json);
        try {
            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT id, aggregate_id FROM outbox WHERE aggregate_type = 'schema-test' AND id = ?", eventId);
            assertThat(row.get("id")).isEqualTo(eventId);
            assertThat(row.get("aggregate_id")).isEqualTo(entityId);
        } finally {
            jdbc.update("DELETE FROM outbox WHERE aggregate_type = 'schema-test'");
        }
    }

    @Test
    void rowLevelTtlIsSet() {
        JdbcTemplate jdbc = jdbc();
        expectedTtls().forEach((table, interval) -> {
            String ddl = jdbc.queryForObject("SELECT create_statement FROM [SHOW CREATE TABLE " + table + "]",
                    String.class);
            assertThat(ddl).as("TTL of " + table)
                    .contains("ttl = 'on'")
                    .contains("ttl_expire_after = '" + interval + "'");
        });
    }

    @Test
    void idempotencyRecordsExpireAtTheirExpiresAt() {
        String ddl = jdbc().queryForObject("SELECT create_statement FROM [SHOW CREATE TABLE idempotency_record]",
                String.class);

        assertThat(ddl).contains("ttl = 'on'")
                .contains("ttl_expiration_expression = 'expires_at'");
    }

    @Test
    void expiredIdempotencyKeyIsClaimedAgainBeforeTheTtlJobDeletesIt() {
        String scope = "schema-test";
        String key = UUID.randomUUID().toString();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        byte[] fingerprint = new byte[32];
        JdbcTemplate jdbc = jdbc();

        try {
            assertThat(idempotencyRepository.acquire(scope, key, fingerprint, first, Instant.now().minusSeconds(60)))
                    .contains(first);
            assertThat(idempotencyRepository.acquire(scope, key, fingerprint, second, Instant.now().plusSeconds(60)))
                    .contains(second);
            assertThat(idempotencyRepository.acquire(scope, key, fingerprint, UUID.randomUUID(),
                    Instant.now().plusSeconds(60)))
                    .isEmpty();
        } finally {
            jdbc.update("DELETE FROM idempotency_record WHERE scope = ?", scope);
        }
    }
}
