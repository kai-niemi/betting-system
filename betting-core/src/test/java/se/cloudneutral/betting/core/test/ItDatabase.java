package se.cloudneutral.betting.core.test;

import java.util.List;

import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Brings a {@code *_it} database back to empty before migrating it.
 */
public final class ItDatabase {
    private ItDatabase() {
    }

    /**
     * Refuses anything but a {@code *_it} database, cancels its changefeed jobs, runs Flyway clean,
     * then drops the enum types Flyway's clean leaves behind on CockroachDB (otherwise V1's
     * {@code create type if not exists} silently keeps a stale definition).
     *
     * @return the database name
     */
    public static String clean(Flyway flyway) {
        JdbcTemplate jdbc = new JdbcTemplate(flyway.getConfiguration().getDataSource());

        String database = jdbc.queryForObject("SELECT current_database()", String.class);
        if (database == null || !database.endsWith("_it")) {
            throw new IllegalStateException("Refusing to clean database '" + database
                                            + "': integration tests only run against *_it databases");
        }

        ChangefeedJobs.cancelActive(jdbc, database);
        flyway.clean();

        List<String> enums = jdbc.queryForList(
                "SELECT name FROM [SHOW ENUMS] WHERE schema = 'public'", String.class);
        enums.forEach(name -> jdbc.execute("DROP TYPE IF EXISTS public.\"" + name + "\""));

        return database;
    }
}
