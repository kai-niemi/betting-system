package se.cloudneutral.betting.wallet;

import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.zaxxer.hikari.HikariDataSource;

import se.cloudneutral.betting.core.test.ChangefeedJobs;
import se.cloudneutral.betting.core.test.IntegrationTest;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Smoke test: the context boots under the {@code it} profile and Flyway migrates
 * {@code wallet_it} from clean, including the changefeed DDL with {@code it_} topic names.
 * Exactly one active changefeed job per topic must exist, however often this runs.
 */
@IntegrationTest
class WalletContextTest {
    @Autowired
    private DataSource dataSource;

    @Autowired
    private HikariDataSource targetDataSource;

    @Test
    void contextLoadsAndMigratesItDatabaseWithPrefixedChangefeeds() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);

        assertThat(jdbc.queryForObject("SELECT current_database()", String.class))
                .isEqualTo("wallet_it");

        assertThat(jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank", String.class))
                .containsExactly("1");

        List<String> sinks = ChangefeedJobs.activeForDatabase(jdbc, "wallet_it").stream()
                .map(ChangefeedJobs.Job::sinkUri)
                .toList();

        assertThat(sinks).containsExactlyInAnyOrder(
                "kafka://kafka:29092?topic_name=it_wallet-registration",
                "kafka://kafka:29092?topic_name=it_wallet-placement",
                "kafka://kafka:29092?topic_name=it_wallet-settlement");
    }

    @Test
    void poolIsSerializableWithAutoCommitFromConfiguration() {
        // Set in application.yml, not in code (DESIGN.md, Why SERIALIZABLE). CockroachDB defaults to
        // SERIALIZABLE anyway, so only the pool's configuration shows the setting took effect.
        assertThat(targetDataSource.getTransactionIsolation()).isEqualTo("TRANSACTION_SERIALIZABLE");
        assertThat(targetDataSource.isAutoCommit()).isTrue();
    }
}
