package se.cloudneutral.betting.customer.repository;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.mockito.Mockito;

import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;

/**
 * In-memory stand-in for {@link SagaStepRepository} in unit tests. {@link #rollback(UUID)} drops
 * the uncommitted claim of a simulated rolled-back attempt.
 */
public class InMemorySagaStepRepository extends SagaStepRepository {
    private final Map<String, SagaStep> rows = new HashMap<>();

    public InMemorySagaStepRepository() {
        super(Mockito.mock(DataSource.class));
    }

    private static String key(UUID sagaId, String step) {
        return sagaId + "/" + step;
    }

    @Override
    public boolean claim(UUID sagaId, String step) {
        return rows.putIfAbsent(key(sagaId, step),
                new SagaStep(sagaId, step, SagaStep.State.DONE, null, null, null)) == null;
    }

    @Override
    public boolean insertCompensated(UUID sagaId, String step) {
        return rows.putIfAbsent(key(sagaId, step),
                new SagaStep(sagaId, step, SagaStep.State.COMPENSATED, null, null, null)) == null;
    }

    @Override
    public Optional<SagaStep> findForUpdate(UUID sagaId, String step) {
        return Optional.ofNullable(rows.get(key(sagaId, step)));
    }

    @Override
    public void complete(UUID sagaId, String step, Status outcome, Money amount, OffsetDateTime periodStart) {
        rows.computeIfPresent(key(sagaId, step),
                (k, row) -> new SagaStep(sagaId, step, row.state(), outcome, amount, periodStart));
    }

    @Override
    public void markCompensated(UUID sagaId, String step) {
        rows.computeIfPresent(key(sagaId, step),
                (k, row) -> new SagaStep(sagaId, step, SagaStep.State.COMPENSATED, row.outcome(), row.amount(),
                        row.periodStart()));
    }

    public Optional<SagaStep> get(UUID sagaId, String step) {
        return Optional.ofNullable(rows.get(key(sagaId, step)));
    }

    public void rollback(UUID sagaId) {
        rows.keySet().removeIf(k -> k.startsWith(sagaId + "/"));
    }
}
