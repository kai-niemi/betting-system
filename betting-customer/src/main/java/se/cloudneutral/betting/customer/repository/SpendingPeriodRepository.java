package se.cloudneutral.betting.customer.repository;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.core.annotation.TransactionMandatory;

/**
 * JDBC access to {@code spending_period}: the amount a customer has spent per aligned period.
 * All methods join the caller's transaction.
 */
@Repository
public class SpendingPeriodRepository {
    private final JdbcTemplate jdbcTemplate;

    public SpendingPeriodRepository(DataSource dataSource) {
        this.jdbcTemplate = new JdbcTemplate(dataSource);
    }

    /**
     * Adds the amount to the customer's spending in the period, if the result stays within the budget.
     * The first placement in a period creates its row (the caller rejects an amount above the budget
     * before calling). A concurrent acquisition for the same period waits for the other transaction.
     *
     * @return the period the amount was taken in, empty if the budget would be exceeded
     */
    @TransactionMandatory
    public Optional<OffsetDateTime> acquire(UUID customerId, OffsetDateTime periodStart, Money amount, Money budget) {
        return jdbcTemplate.query(
                "INSERT INTO spending_period (customer_id, period_start, spent, budget, currency) "
                + "VALUES (?, ?, ?, ?, ?) "
                + "ON CONFLICT (customer_id, period_start) DO UPDATE "
                + "SET spent = spending_period.spent + excluded.spent "
                + "WHERE spending_period.spent + excluded.spent <= spending_period.budget "
                + "RETURNING period_start",
                (rs, rowNum) -> rs.getObject("period_start", OffsetDateTime.class),
                customerId, periodStart, amount.getAmount(), budget.getAmount(),
                budget.getCurrency().getCurrencyCode()).stream().findFirst();
    }

    /**
     * Gives back an amount taken in the given period. A period whose row has expired is left alone.
     *
     * @return true if the period's row was found and decremented
     */
    @TransactionMandatory
    public boolean release(UUID customerId, OffsetDateTime periodStart, Money amount) {
        return jdbcTemplate.update("UPDATE spending_period SET spent = spent - ? "
                                   + "WHERE customer_id = ? AND period_start = ?",
                amount.getAmount(), customerId, periodStart) == 1;
    }
}
