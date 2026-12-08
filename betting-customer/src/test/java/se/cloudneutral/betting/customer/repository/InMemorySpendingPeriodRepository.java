package se.cloudneutral.betting.customer.repository;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.mockito.Mockito;

import se.cloudneutral.betting.api.model.Money;

/**
 * In-memory stand-in for {@link SpendingPeriodRepository} in unit tests, with the same rules as the
 * conditional upsert: the first acquisition creates the period's row, later ones add to it only within
 * the budget, and a release decrements the given period only.
 */
public class InMemorySpendingPeriodRepository extends SpendingPeriodRepository {
    private record Row(BigDecimal spent, BigDecimal budget) {
    }

    private final Map<String, Row> rows = new HashMap<>();

    public InMemorySpendingPeriodRepository() {
        super(Mockito.mock(DataSource.class));
    }

    private static String key(UUID customerId, OffsetDateTime periodStart) {
        return customerId + "/" + periodStart.toInstant();
    }

    @Override
    public Optional<OffsetDateTime> acquire(UUID customerId, OffsetDateTime periodStart, Money amount, Money budget) {
        String key = key(customerId, periodStart);
        Row row = rows.get(key);
        if (row == null) {
            rows.put(key, new Row(amount.getAmount(), budget.getAmount()));
            return Optional.of(periodStart);
        }
        BigDecimal spent = row.spent().add(amount.getAmount());
        if (spent.compareTo(row.budget()) > 0) {
            return Optional.empty();
        }
        rows.put(key, new Row(spent, row.budget()));
        return Optional.of(periodStart);
    }

    @Override
    public boolean release(UUID customerId, OffsetDateTime periodStart, Money amount) {
        Row row = rows.get(key(customerId, periodStart));
        if (row == null) {
            return false;
        }
        rows.put(key(customerId, periodStart), new Row(row.spent().subtract(amount.getAmount()), row.budget()));
        return true;
    }
}
