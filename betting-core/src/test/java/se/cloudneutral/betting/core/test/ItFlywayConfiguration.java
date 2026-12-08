package se.cloudneutral.betting.core.test;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Replaces the services' validate-and-migrate strategy under integration tests:
 * refuse anything but a {@code *_it} database, cancel that database's changefeed jobs
 * (dropping the outbox table alone does not stop them), then clean and migrate.
 * <p>
 * {@code CANCEL JOB} is asynchronous and the clean does not wait for it, so a job the table drop
 * overtakes ends {@code failed} ("relation outbox is being dropped") instead of {@code canceled}.
 * Both are terminal states; waiting for {@code canceled} would add up to ~40s per test class.
 */
@TestConfiguration(proxyBeanMethods = false)
public class ItFlywayConfiguration {
    private static final Logger logger = LoggerFactory.getLogger(ItFlywayConfiguration.class);

    @Bean
    @Primary
    public FlywayMigrationStrategy itCleanAndMigrate() {
        return flyway -> {
            String database = ItDatabase.clean(flyway);
            logger.info("Cleaned database {} (changefeeds cancelled, enum types dropped)", database);
            flyway.migrate();
        };
    }
}
