package se.cloudneutral.betting.wallet;

import java.util.Map;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import se.cloudneutral.betting.core.test.AbstractSchemaTest;
import se.cloudneutral.betting.core.test.IntegrationTest;
import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
class WalletSchemaTest extends AbstractSchemaTest {
    @Autowired
    private DataSource dataSource;

    @Override
    protected Map<String, String> expectedTtls() {
        return Map.of("outbox", "01:00:00");
    }

    @Test
    void onlyApprovedNeverCompensatedSagaStepsExpire() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String ddl = jdbc.queryForObject("SELECT create_statement FROM [SHOW CREATE TABLE saga_step]", String.class);

        assertThat(ddl).contains("ttl = 'on'")
                .contains("ttl_expiration_expression = e'CASE WHEN state = \\'DONE\\' AND outcome = \\'APPROVED\\' "
                          + "THEN updated_at + INTERVAL \\'8 days\\' ELSE NULL END'");
    }
}
