package se.cloudneutral.betting.core.test;

import java.util.List;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs the service's <b>production</b> {@link FlywayMigrationStrategy} ({@code validateAndMigrate}),
 * not the {@code @Primary} test strategy that {@link IntegrationTest} installs.
 * Subclasses are annotated {@link IntegrationTest} and supply the expected migration versions
 * and number of changefeeds.
 * <p>
 * Cleans and re-migrates the database of the shared context in place. It ends migrated, seeded and
 * with its changefeeds, as at context start; rows written by earlier classes are gone.
 */
public abstract class AbstractProductionMigrationStrategyTest {
    @Autowired
    private Flyway flyway;

    @Autowired
    @Qualifier("validateAndMigrate")
    private FlywayMigrationStrategy productionStrategy;

    protected abstract List<String> expectedVersions();

    protected abstract int expectedChangefeeds();

    @Test
    void productionStrategyMigratesEmptyDatabaseAndValidatesMigratedOne() {
        JdbcTemplate jdbc = new JdbcTemplate(flyway.getConfiguration().getDataSource());
        String database = jdbc.queryForObject("SELECT current_database()", String.class);
        assertThat(database).endsWith("_it");

        // Empty database: the demo's state right after scripts/reset-all.sh
        ItDatabase.clean(flyway);
        assertThat(flyway.info().applied()).isEmpty();

        productionStrategy.migrate(flyway);
        assertThat(appliedVersions(jdbc)).containsExactlyElementsOf(expectedVersions());
        assertThat(ChangefeedJobs.activeForDatabase(jdbc, database)).hasSize(expectedChangefeeds());

        // Migrated database: the demo's state on every later start
        productionStrategy.migrate(flyway);
        assertThat(appliedVersions(jdbc)).containsExactlyElementsOf(expectedVersions());
        assertThat(ChangefeedJobs.activeForDatabase(jdbc, database)).hasSize(expectedChangefeeds());

        // migrate() still rejects a changed applied migration with FlywayValidateException,
        // which is what the dev strategy's cleanOnValidationFailure catches.
        jdbc.update("UPDATE flyway_schema_history SET checksum = checksum + 1 WHERE version = '1'");
        assertThatThrownBy(() -> productionStrategy.migrate(flyway))
                .isInstanceOf(FlywayValidateException.class);
        flyway.repair();
    }

    private static List<String> appliedVersions(JdbcTemplate jdbc) {
        return jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank", String.class);
    }
}
