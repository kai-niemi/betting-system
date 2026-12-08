package se.cloudneutral.betting.customer;

import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import se.cloudneutral.betting.core.test.AbstractSchemaTest;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.customer.repository.SagaStepRepository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@IntegrationTest
class CustomerSchemaTest extends AbstractSchemaTest {
    @Autowired
    private DataSource dataSource;

    @Autowired
    private SagaStepRepository sagaStepRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Override
    protected Map<String, String> expectedTtls() {
        return Map.of("outbox", "01:00:00");
    }

    @Test
    void sagaStepRowsNeverExpire() {
        // No ledger to fall back on: an expired row would let a redelivery take spending credits again
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        UUID sagaId = UUID.randomUUID();
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                sagaStepRepository.claim(sagaId, "placement.spending"));

        String ddl = jdbc.queryForObject("SELECT create_statement FROM [SHOW CREATE TABLE saga_step]", String.class);
        assertThat(ddl).doesNotContain("ttl").doesNotContain("crdb_internal_expiration");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM [SHOW COLUMNS FROM saga_step] "
                                       + "WHERE column_name = 'crdb_internal_expiration'", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM saga_step WHERE saga_id = ?", Long.class, sagaId)).isOne();
    }

    @Test
    void everyCustomerHasASpendingBudget() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        UUID id = UUID.randomUUID();
        try {
            assertThatThrownBy(() -> jdbc.update("INSERT INTO customer (id, email, name, jurisdiction, status) "
                                                 + "VALUES (?, ?, 'Ada', 'SE', 'APPROVED')", id, id + "@betting.com"))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("spending_budget_amount");
        } finally {
            jdbc.update("DELETE FROM customer WHERE id = ?", id);
        }
    }
}
