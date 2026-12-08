package se.cloudneutral.betting.wallet.repository;

import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.TransactionMandatory;

/**
 * JDBC access to {@code saga_step}. All methods join the caller's transaction.
 */
@Repository
public class SagaStepRepository {
    private final JdbcTemplate jdbcTemplate;

    public SagaStepRepository(DataSource dataSource) {
        this.jdbcTemplate = new JdbcTemplate(dataSource);
    }

    /**
     * Claims the step for its forward action. A concurrent claim of the same step waits for the
     * other transaction and then inserts nothing.
     *
     * @return true if this call claimed the step, false if a record already exists
     */
    @TransactionMandatory
    public boolean claim(UUID sagaId, String step) {
        return jdbcTemplate.update("INSERT INTO saga_step (saga_id, step, state) VALUES (?, ?, 'DONE') "
                                   + "ON CONFLICT (saga_id, step) DO NOTHING", sagaId, step) == 1;
    }

    /**
     * Records a compensation that arrived before its request (or after its record expired).
     *
     * @return true if inserted, false if a record already exists
     */
    @TransactionMandatory
    public boolean insertCompensated(UUID sagaId, String step) {
        return jdbcTemplate.update("INSERT INTO saga_step (saga_id, step, state) VALUES (?, ?, 'COMPENSATED') "
                                   + "ON CONFLICT (saga_id, step) DO NOTHING", sagaId, step) == 1;
    }

    @TransactionMandatory
    public Optional<SagaStep> findForUpdate(UUID sagaId, String step) {
        return jdbcTemplate.query("SELECT saga_id, step, state, outcome FROM saga_step "
                                  + "WHERE saga_id = ? AND step = ? FOR UPDATE",
                (rs, rowNum) -> {
                    String outcome = rs.getString("outcome");
                    return new SagaStep(
                            rs.getObject("saga_id", UUID.class),
                            rs.getString("step"),
                            SagaStep.State.valueOf(rs.getString("state")),
                            outcome == null ? null : Status.valueOf(outcome));
                },
                sagaId, step).stream().findFirst();
    }

    @TransactionMandatory
    public void complete(UUID sagaId, String step, Status outcome) {
        jdbcTemplate.update("UPDATE saga_step SET outcome = ?, updated_at = now() WHERE saga_id = ? AND step = ?",
                outcome.name(), sagaId, step);
    }

    @TransactionMandatory
    public void markCompensated(UUID sagaId, String step) {
        jdbcTemplate.update("UPDATE saga_step SET state = 'COMPENSATED', updated_at = now() "
                            + "WHERE saga_id = ? AND step = ?", sagaId, step);
    }
}
