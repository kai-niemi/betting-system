package se.cloudneutral.betting.core.test;

import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Reads CockroachDB changefeed jobs for one database. A job belongs to a database when one of
 * its {@code full_table_names} starts with {@code <database>.} (SHOW CHANGEFEED JOBS leaves
 * {@code database_name} NULL for CDC queries).
 */
public final class ChangefeedJobs {
    private static final Set<String> TERMINAL = Set.of("canceled", "cancel-requested", "failed", "succeeded",
            "reverting");

    public record Job(long jobId, String status, String sinkUri, List<String> tables) {
        public boolean active() {
            return !TERMINAL.contains(status);
        }
    }

    private ChangefeedJobs() {
    }

    public static List<Job> forDatabase(JdbcTemplate jdbc, String database) {
        String prefix = database + ".";
        return jdbc.query("SELECT job_id, status, sink_uri, full_table_names FROM [SHOW CHANGEFEED JOBS]",
                        (rs, rowNum) -> new Job(rs.getLong(1), rs.getString(2), rs.getString(3), tables(rs.getArray(4))))
                .stream()
                .filter(job -> job.tables().stream().anyMatch(t -> t.startsWith(prefix)))
                .toList();
    }

    public static List<Job> activeForDatabase(JdbcTemplate jdbc, String database) {
        return forDatabase(jdbc, database).stream().filter(Job::active).toList();
    }

    /**
     * Requests cancellation of every active changefeed job of the database. Asynchronous:
     * jobs may still be running when this returns.
     *
     * @return number of jobs cancelled
     */
    public static int cancelActive(JdbcTemplate jdbc, String database) {
        List<Job> jobs = activeForDatabase(jdbc, database);
        jobs.forEach(job -> jdbc.update("CANCEL JOB " + job.jobId()));
        return jobs.size();
    }

    private static List<String> tables(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        return Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }
}
